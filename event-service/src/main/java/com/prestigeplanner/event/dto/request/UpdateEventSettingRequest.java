package com.prestigeplanner.event.dto.request;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class UpdateEventSettingRequest {
    private String settingKey, settingValue, valueType;
}
