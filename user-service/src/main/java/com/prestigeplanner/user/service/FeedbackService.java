package com.prestigeplanner.user.service;

import com.prestigeplanner.user.dto.request.*;
import com.prestigeplanner.user.dto.response.*;

public interface FeedbackService {
    FeedbackPageResponse page();

    void action(FeedbackActionRequest request);
}
