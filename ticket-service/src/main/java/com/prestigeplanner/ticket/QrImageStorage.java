package com.prestigeplanner.ticket;

import java.io.IOException;

interface QrImageStorage {
    String upload(String storageKey, byte[] pngBytes) throws IOException;
}
