#include <windows.h>
#include <appmodel.h>
#include <roapi.h>
#include <sddl.h>
#include <taskschd.h>
#include <comdef.h>
#include <winrt/Windows.ApplicationModel.Background.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Foundation.Metadata.h>
#include <winrt/Windows.Networking.Connectivity.h>
#include <atomic>
#include <map>
#include <memory>
#include <string>
#include <vector>

#pragma comment(lib, "taskschd.lib")
#pragma comment(lib, "oleaut32.lib")
#pragma comment(lib, "comsuppw.lib")

namespace {
using namespace winrt::Windows::ApplicationModel::Background;
using winrt::check_hresult;

constexpr wchar_t taskName[] = L"PodAura RSS";
constexpr GUID taskClass{0x8019c301, 0x54b4, 0x4206, {0xa3, 0x5b, 0x12, 0xaf, 0x12, 0x57, 0x89, 0x77}};
std::atomic_bool cancelled{false};

struct Apartment {
    HRESULT result = RoInitialize(RO_INIT_MULTITHREADED);
    Apartment() {
        if (result != RPC_E_CHANGED_MODE) check_hresult(result);
    }
    ~Apartment() { if (SUCCEEDED(result)) RoUninitialize(); }
};

bool packaged() {
    UINT32 length = 0;
    auto status = GetCurrentPackageFullName(&length, nullptr);
    if (status == APPMODEL_ERROR_NO_PACKAGE) return false;
    if (status != ERROR_INSUFFICIENT_BUFFER) check_hresult(HRESULT_FROM_WIN32(status));
    return true;
}

int configurePackaged(unsigned interval, long long nextRun, bool retry, long long now) {
    using winrt::Windows::Foundation::Metadata::ApiInformation;
    if (!ApiInformation::IsMethodPresent(L"Windows.ApplicationModel.Background.BackgroundTaskBuilder",
                                         L"SetTaskEntryPointClsid")) return interval || retry ? 2 : 0;
    // TimeTrigger is relative. Identify an existing timer by its due slot, never by
    // the shrinking delay. A retry trigger must not replace a nearly due RSS timer.
    const std::wstring prefix = std::wstring(taskName) + L" ";
    std::map<std::wstring, unsigned> needed;
    if (interval) {
        const auto remaining = nextRun > now ? static_cast<unsigned>((nextRun - now + 59999) / 60000) : interval;
        needed[prefix + std::to_wstring(interval) + L" " + std::to_wstring(nextRun)] =
            remaining < 15 ? 15 : remaining;
    }
    if (retry) needed[prefix + L"retry"] = 15;
    bool registered = false;
    std::vector<IBackgroundTaskRegistration> previous;
    for (auto const &entry : BackgroundTaskRegistration::AllTasks()) {
        auto registration = entry.Value();
        const std::wstring current(registration.Name().c_str());
        if (current != taskName && current.find(prefix) != 0) continue;
        registered = true;
        if (!needed.erase(current)) previous.push_back(registration);
    }
    if (interval || retry) {
        auto access = BackgroundExecutionManager::GetAccessStatus();
        if (!registered && access == BackgroundAccessStatus::Unspecified) {
            access = BackgroundExecutionManager::RequestAccessAsync().get();
        }
        if (access != BackgroundAccessStatus::AlwaysAllowed &&
            access != BackgroundAccessStatus::AllowedSubjectToSystemPolicy) return 1;
        for (const auto &[name, minutes] : needed) {
            BackgroundTaskBuilder builder;
            builder.Name(name);
            builder.SetTaskEntryPointClsid(taskClass);
            builder.SetTrigger(TimeTrigger{minutes, false});
            builder.Register();
        }
    }
    for (const auto &registration : previous) registration.Unregister(false);
    return 0;
}

std::wstring currentUserSid() {
    HANDLE token;
    winrt::check_bool(OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token));
    winrt::handle holder(token);
    DWORD length = 0;
    GetTokenInformation(token, TokenUser, nullptr, 0, &length);
    auto buffer = std::make_unique<BYTE[]>(length);
    winrt::check_bool(GetTokenInformation(token, TokenUser, buffer.get(), length, &length));
    LPWSTR sid = nullptr;
    winrt::check_bool(ConvertSidToStringSidW(reinterpret_cast<TOKEN_USER *>(buffer.get())->User.Sid, &sid));
    std::wstring result(sid);
    LocalFree(sid);
    return result;
}

// Portable and MSI installs run as the signed-in user. Never store credentials or wake the PC.
int configureUnpackaged(unsigned minutes, long long startMillis) {
    const bool enabled = minutes > 0;
    winrt::com_ptr<ITaskService> service;
    check_hresult(CoCreateInstance(CLSID_TaskScheduler, nullptr, CLSCTX_INPROC_SERVER,
                                   __uuidof(ITaskService), service.put_void()));
    _variant_t empty;
    check_hresult(service->Connect(empty, empty, empty, empty));
    winrt::com_ptr<ITaskFolder> root;
    check_hresult(service->GetFolder(_bstr_t(L"\\"), root.put()));
    const auto sid = currentUserSid();
    _bstr_t name((std::wstring(taskName) + L" " + sid).c_str());
    winrt::com_ptr<IRegisteredTask> existing;
    auto status = root->GetTask(name, existing.put());
    if (FAILED(status) && status != HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND)) check_hresult(status);
    if (existing) {
        VARIANT_BOOL active{};
        check_hresult(existing->get_Enabled(&active));
        // Keep an explicitly disabled entry so future queue changes cannot re-enable it.
        if (!active) return enabled ? 1 : 0;
    }
    if (!enabled) {
        if (existing) check_hresult(root->DeleteTask(name, 0));
        return 0;
    }
    wchar_t executable[32768];
    const auto size = GetModuleFileNameW(nullptr, executable, ARRAYSIZE(executable));
    if (!size || size >= ARRAYSIZE(executable)) return 2;
    winrt::com_ptr<ITaskDefinition> definition;
    check_hresult(service->NewTask(0, definition.put()));
    winrt::com_ptr<IPrincipal> principal;
    check_hresult(definition->get_Principal(principal.put()));
    check_hresult(principal->put_UserId(_bstr_t(sid.c_str())));
    check_hresult(principal->put_LogonType(TASK_LOGON_INTERACTIVE_TOKEN));
    check_hresult(principal->put_RunLevel(TASK_RUNLEVEL_LUA));
    winrt::com_ptr<ITaskSettings> settings;
    check_hresult(definition->get_Settings(settings.put()));
    check_hresult(settings->put_StartWhenAvailable(VARIANT_TRUE));
    check_hresult(settings->put_DisallowStartIfOnBatteries(VARIANT_FALSE));
    check_hresult(settings->put_StopIfGoingOnBatteries(VARIANT_FALSE));
    check_hresult(settings->put_WakeToRun(VARIANT_FALSE));
    check_hresult(settings->put_MultipleInstances(TASK_INSTANCES_IGNORE_NEW));
    winrt::com_ptr<ITriggerCollection> triggers;
    check_hresult(definition->get_Triggers(triggers.put()));
    winrt::com_ptr<ITrigger> trigger;
    check_hresult(triggers->Create(TASK_TRIGGER_TIME, trigger.put()));
    const auto ticks = ((startMillis + 999) / 1000 + 11644473600LL) * 10000000LL;
    FILETIME start{static_cast<DWORD>(ticks), static_cast<DWORD>(ticks >> 32)};
    SYSTEMTIME time{};
    winrt::check_bool(FileTimeToSystemTime(&start, &time));
    wchar_t boundary[32];
    swprintf_s(boundary, L"%04d-%02d-%02dT%02d:%02d:%02dZ", time.wYear, time.wMonth,
               time.wDay, time.wHour, time.wMinute, time.wSecond);
    check_hresult(trigger->put_StartBoundary(_bstr_t(boundary)));
    winrt::com_ptr<IRepetitionPattern> repetition;
    check_hresult(trigger->get_Repetition(repetition.put()));
    const auto duration = L"PT" + std::to_wstring(minutes) + L"M";
    check_hresult(repetition->put_Interval(_bstr_t(duration.c_str())));
    winrt::com_ptr<IActionCollection> actions;
    check_hresult(definition->get_Actions(actions.put()));
    winrt::com_ptr<IAction> action;
    check_hresult(actions->Create(TASK_ACTION_EXEC, action.put()));
    auto exec = action.as<IExecAction>();
    check_hresult(exec->put_Path(_bstr_t(executable)));
    check_hresult(exec->put_Arguments(_bstr_t(L"--podaura-background-sync")));
    winrt::com_ptr<IRegisteredTask> registered;
    check_hresult(root->RegisterTaskDefinition(name, definition.get(), TASK_CREATE_OR_UPDATE,
        _variant_t(sid.c_str()), empty, TASK_LOGON_INTERACTIVE_TOKEN, empty, registered.put()));
    return 0;
}

struct Activation {
    winrt::handle ready{CreateEventW(nullptr, TRUE, FALSE, nullptr)};
    Activation() { if (!ready) winrt::throw_last_error(); }
    BackgroundTaskDeferral deferral{nullptr};
};

struct SyncTask : winrt::implements<SyncTask, IBackgroundTask> {
    explicit SyncTask(std::shared_ptr<Activation> request) : request(std::move(request)) {}
    std::shared_ptr<Activation> request;
    void Run(IBackgroundTaskInstance const &task) {
        task.Canceled([](auto const &, auto) { cancelled.store(true); });
        request->deferral = task.GetDeferral();
        SetEvent(request->ready.get());
    }
};

struct Factory : winrt::implements<Factory, IClassFactory> {
    explicit Factory(std::shared_ptr<Activation> request) : request(std::move(request)) {}
    std::shared_ptr<Activation> request;
    HRESULT __stdcall CreateInstance(IUnknown *outer, REFIID iid, void **value) noexcept override {
        if (outer) return CLASS_E_NOAGGREGATION;
        try {
            return winrt::make_self<SyncTask>(request)->QueryInterface(iid, value);
        } catch (...) { return winrt::to_hresult(); }
    }
    HRESULT __stdcall LockServer(BOOL) noexcept override { return S_OK; }
};
}

extern "C" __declspec(dllexport) int podaura_sync_configure(
    int intervalMinutes, long long nextRunMillis, int retry, int /*claim*/) noexcept {
    try {
        Apartment apartment;
        FILETIME time;
        GetSystemTimeAsFileTime(&time);
        const auto ticks = (static_cast<long long>(time.dwHighDateTime) << 32) | time.dwLowDateTime;
        const auto now = ticks / 10000LL - 11644473600000LL;
        if (packaged()) return configurePackaged(intervalMinutes, nextRunMillis, retry != 0, now);
        const unsigned minutes = retry ? 15 : intervalMinutes;
        const auto start = nextRunMillis > now && (!retry || nextRunMillis < now + 900000)
            ? nextRunMillis : now + minutes * 60000LL;
        return configureUnpackaged(minutes, start);
    } catch (...) { return 2; }
}

extern "C" __declspec(dllexport) int podaura_sync_conditions() noexcept {
    using namespace winrt::Windows::Networking::Connectivity;
    int flags = 0;
    try {
        Apartment apartment;
        auto profile = NetworkInformation::GetInternetConnectionProfile();
        if (profile && profile.GetNetworkConnectivityLevel() == NetworkConnectivityLevel::InternetAccess) {
            flags |= 1;
            auto cost = profile.GetConnectionCost();
            if (cost.NetworkCostType() == NetworkCostType::Unrestricted &&
                !cost.Roaming() && !cost.OverDataLimit() && !cost.ApproachingDataLimit()) flags |= 2;
        }
    } catch (...) { /* Unknown metering never satisfies an unmetered constraint. */ }
    SYSTEM_POWER_STATUS power{};
    if (!GetSystemPowerStatus(&power)) return flags | (255 << 8);
    if (power.ACLineStatus == 1 || (power.BatteryFlag != 255 && (power.BatteryFlag & 128))) flags |= 4;
    return flags | (power.BatteryLifePercent << 8);
}

extern "C" __declspec(dllexport) int podaura_sync_cancelled() noexcept {
    return cancelled.load() ? 1 : 0;
}

extern "C" __declspec(dllexport) void podaura_sync_serve(void (*run)()) noexcept {
    try {
        Apartment apartment;
        if (!packaged()) return;
        auto activation = std::make_shared<Activation>();
        auto factory = winrt::make_self<Factory>(activation);
        DWORD cookie = 0;
        check_hresult(CoRegisterClassObject(taskClass, factory.get(), CLSCTX_LOCAL_SERVER,
                                            REGCLS_SINGLEUSE, &cookie));
        auto status = WaitForSingleObject(activation->ready.get(), 30000);
        CoRevokeClassObject(cookie);
        if (status == WAIT_OBJECT_0) {
            if (!cancelled.load()) run();
            activation->deferral.Complete();
        }
    } catch (...) {
        OutputDebugStringW(L"PodAura: background activation failed\n");
    }
}
