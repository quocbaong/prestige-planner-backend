package com.prestigeplanner.ticket.client;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import java.io.IOException;

public interface QrImageStorage {
    String upload(String storageKey, byte[] pngBytes) throws IOException;
}
