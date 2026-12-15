#pragma once

#define PODAURA_PUBLIC __attribute__((visibility("default")))
PODAURA_PUBLIC int podaura_sync_conditions(void);
PODAURA_PUBLIC int podaura_sync_installed(void);
PODAURA_PUBLIC int podaura_sync_configure(int intervalMinutes, long long nextRunMillis, int retry, int claim);
PODAURA_PUBLIC int podaura_sync_lock(const char *path);
PODAURA_PUBLIC void podaura_sync_unlock(int fd);
