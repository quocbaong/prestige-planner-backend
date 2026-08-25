package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

public interface SampleOrderService {
    String TOPIC = "prestige-planner.order-created.events.v1";

    SampleOrderCreatedResponse create(String description);
}
