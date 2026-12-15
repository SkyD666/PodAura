#import "PodAuraBackground.h"
#import <Foundation/Foundation.h>
#import <IOKit/ps/IOPowerSources.h>
#import <IOKit/ps/IOPSKeys.h>
#import <Network/Network.h>
#import <ServiceManagement/ServiceManagement.h>
#import <errno.h>
#import <fcntl.h>
#import <unistd.h>

static NSString *const syncLabel = @"com.skyd.podaura.rss-sync";
static NSString *const retryLabel = @"com.skyd.podaura.rss-retry";

int podaura_sync_lock(const char *path) {
    int fd = open(path, O_RDWR | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return -2;
    // FileChannel.tryLock uses POSIX record locks on macOS.
    struct flock lock = { .l_type = F_WRLCK, .l_whence = SEEK_SET };
    if (fcntl(fd, F_SETLK, &lock) == 0) return fd;
    int busy = errno == EACCES || errno == EAGAIN;
    close(fd);
    return busy ? -1 : -2;
}

void podaura_sync_unlock(int fd) {
    close(fd);
}

// Low bits: connected, unmetered, external power. High byte: percentage or 255.
int podaura_sync_conditions(void) {
    @autoreleasepool {
        static nw_path_monitor_t monitor;
        static dispatch_once_t once;
        static dispatch_semaphore_t initial;
        static int network;
        dispatch_once(&once, ^{
            initial = dispatch_semaphore_create(0);
            monitor = nw_path_monitor_create();
            nw_path_monitor_set_queue(monitor, dispatch_queue_create("com.skyd.podaura.network", NULL));
            nw_path_monitor_set_update_handler(monitor, ^(nw_path_t path) {
                int flags = 0;
                if (nw_path_get_status(path) == nw_path_status_satisfied) {
                    flags = nw_path_is_expensive(path) ? 1 : 3;
                }
                __atomic_store_n(&network, flags, __ATOMIC_RELEASE);
                dispatch_semaphore_signal(initial);
            });
            nw_path_monitor_start(monitor);
            dispatch_semaphore_wait(initial, dispatch_time(DISPATCH_TIME_NOW, 2 * NSEC_PER_SEC));
        });
        int flags = __atomic_load_n(&network, __ATOMIC_ACQUIRE);
        CFTypeRef info = IOPSCopyPowerSourcesInfo();
        if (!info) return flags | (255 << 8);
        NSArray *sources = CFBridgingRelease(IOPSCopyPowerSourcesList(info));
        int percent = 255;
        BOOL battery = NO;
        for (id source in sources) {
            NSDictionary *details = (__bridge NSDictionary *)IOPSGetPowerSourceDescription(
                info, (__bridge CFTypeRef)source);
            if (![details[@kIOPSTypeKey] isEqualToString:@kIOPSInternalBatteryType]) continue;
            battery = YES;
            NSNumber *capacity = details[@kIOPSCurrentCapacityKey];
            int max = [details[@kIOPSMaxCapacityKey] intValue];
            if (capacity && max > 0) percent = capacity.intValue * 100 / max;
            break;
        }
        CFStringRef power = IOPSGetProvidingPowerSourceType(info);
        if ((!battery && sources) || (power && CFEqual(power, CFSTR(kIOPSACPowerValue)))) flags |= 4;
        CFRelease(info);
        return flags | (percent << 8);
    }
}

static int launchctl(NSArray<NSString *> *arguments) {
    NSTask *task = [NSTask new];
    task.executableURL = [NSURL fileURLWithPath:@"/bin/launchctl"];
    task.arguments = arguments;
    task.standardOutput = NSFileHandle.fileHandleWithNullDevice;
    task.standardError = NSFileHandle.fileHandleWithNullDevice;
    if (![task launchAndReturnError:nil]) return -1;
    [task waitUntilExit];
    return task.terminationStatus;
}

static BOOL requiresApproval(NSURL *url) {
    if (@available(macOS 13, *)) {
        return [SMAppService statusForLegacyURL:url] == SMAppServiceStatusRequiresApproval;
    }
    return NO;
}

static BOOL installed(NSBundle *bundle) {
    if (![bundle.bundleIdentifier isEqualToString:@"com.skyd.podaura"] ||
        ![bundle.bundlePath.pathExtension isEqualToString:@"app"] ||
        [bundle.bundlePath containsString:@"/AppTranslocation/"] ||
        !bundle.executablePath.isAbsolutePath) return NO;
    NSNumber *readOnly = nil;
    [bundle.bundleURL getResourceValue:&readOnly forKey:NSURLVolumeIsReadOnlyKey error:nil];
    return !readOnly.boolValue;
}

int podaura_sync_installed(void) {
    @autoreleasepool { return installed(NSBundle.mainBundle); }
}

// Round up to a wall-clock minute. Waking just before the due time would skip an entire period.
static NSArray *calendar(int minutes, long long nextRunMillis) {
    if (!minutes) return nil;
    NSDate *date = [NSDate dateWithTimeIntervalSince1970:((nextRunMillis + 59999) / 60000) * 60];
    NSCalendar *local = NSCalendar.currentCalendar;
    NSInteger start = [local component:NSCalendarUnitHour fromDate:date] * 60 +
                      [local component:NSCalendarUnitMinute fromDate:date];
    NSMutableArray *entries = [NSMutableArray array];
    NSInteger cycle = minutes <= 60 ? 60 : 1440;
    for (NSInteger slot = start % minutes; slot < cycle; slot += minutes) {
        [entries addObject:minutes <= 60 ? @{@"Minute": @(slot)} :
                           @{@"Hour": @(slot / 60), @"Minute": @(slot % 60)}];
    }
    return entries;
}

static const int reloadFromRetryJob = 4;
static NSString *const jobKey = @"PODAURA_SYNC_JOB";

static int configureJob(NSString *label, NSString *executable, NSArray *times) {
    NSFileManager *files = NSFileManager.defaultManager;
    NSURL *folder = [files.homeDirectoryForCurrentUser URLByAppendingPathComponent:@"Library/LaunchAgents"];
    NSURL *url = [folder URLByAppendingPathComponent:[label stringByAppendingString:@".plist"]];
    NSString *domain = [NSString stringWithFormat:@"gui/%u", getuid()];
    NSString *job = [domain stringByAppendingFormat:@"/%@", label];
    BOOL exists = [files fileExistsAtPath:url.path];
    if (exists && requiresApproval(url)) return 1;
    if (!times) {
        if (exists && ![files removeItemAtURL:url error:nil]) return 2;
        if (exists || launchctl(@[@"print", job]) == 0) {
            if (launchctl(@[@"bootout", job]) != 0 && launchctl(@[@"print", job]) == 0) return 2;
        }
        return 0;
    }
    NSDictionary *config = @{
        @"Label": label,
        @"ProgramArguments": @[executable, @"--podaura-background-sync"],
        @"EnvironmentVariables": @{jobKey: label},
        @"RunAtLoad": @YES,
        @"ProcessType": @"Background",
        @"StartCalendarInterval": times,
    };
    BOOL loaded = launchctl(@[@"print", job]) == 0;
    if (exists && [config isEqualToDictionary:[NSDictionary dictionaryWithContentsOfURL:url error:nil]]
        && loaded) return 0;
    // A DST change can shift the local time of a daily trigger. Reloading our own
    // label would kill this process before bootstrap. Let the other job do it.
    if (loaded && [NSProcessInfo.processInfo.environment[jobKey] isEqualToString:label]) {
        return [label isEqualToString:syncLabel] ? reloadFromRetryJob : 0;
    }
    if (![files createDirectoryAtURL:folder withIntermediateDirectories:YES attributes:nil error:nil] ||
        ![config writeToURL:url error:nil]) return 2;
    if (loaded && launchctl(@[@"bootout", job]) != 0) return 2;
    int status = launchctl(@[@"bootstrap", domain, url.path]);
    if (requiresApproval(url)) return 1;
    return status == 0 ? 0 : 2;
}

// Both DMGs share the same jobs. The temporary retry trigger can be added or removed
// without booting out a running RSS job, which would terminate it mid-configuration.
int podaura_sync_configure(int intervalMinutes, long long nextRunMillis, int retry, int claim) {
    @autoreleasepool {
        NSBundle *bundle = NSBundle.mainBundle;
        if (!installed(bundle)) return 3;
        NSString *ownerKey = @"PodAuraSyncOwner";
        NSUserDefaults *defaults = NSUserDefaults.standardUserDefaults;
        if (claim) {
            [defaults setObject:bundle.bundlePath forKey:ownerKey];
        } else if (intervalMinutes || retry) {
            NSString *path = [defaults stringForKey:ownerKey];
            if (path) {
                bundle = [NSBundle bundleWithPath:path];
                if (!installed(bundle)) return 2;
            }
        }
        NSString *executable = bundle.executablePath;
        if (!intervalMinutes && [NSProcessInfo.processInfo.environment[jobKey] isEqualToString:syncLabel]) {
            // Withdrawing the running job must be the final operation.
            int result = configureJob(retryLabel, executable, retry ? calendar(15, 0) : nil);
            if (result && retry) return result;
            return configureJob(syncLabel, executable, nil);
        }
        int status = configureJob(syncLabel, executable, calendar(intervalMinutes, nextRunMillis));
        if (status == reloadFromRetryJob) return configureJob(retryLabel, executable, calendar(15, 0));
        // A disabled RSS job must never be bypassed by registering a retry job.
        int retryStatus = configureJob(retryLabel, executable,
                                       !status && retry ? calendar(15, 0) : nil);
        if (status && (status != 1 || intervalMinutes || retry)) return status;
        return retryStatus == 1 && !retry ? 0 : retryStatus;
    }
}
