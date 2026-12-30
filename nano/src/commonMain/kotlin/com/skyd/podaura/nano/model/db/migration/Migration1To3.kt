package com.skyd.podaura.nano.model.db.migration

import androidx.room3.migration.Migration

// Version 3 restores the exact 3-table schema of version 1 after removing v2's cardViews and attachment tables.
internal val migration1To3 = Migration(startVersion = 1, endVersion = 3) { }
