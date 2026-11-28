package com.shotzok.freekeys;

interface FreeKeysRepository {
    FreeKeysSnapshot load();

    boolean save(FreeKeysSnapshot snapshot);
}
