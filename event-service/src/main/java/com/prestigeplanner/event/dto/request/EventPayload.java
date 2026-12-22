package com.prestigeplanner.event.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

/**
 * The part of an event's payload that reads the same whether the event is being created or updated.
 *
 * <p>{@code EventExceptions.validateRequired} and {@code validatePayload} hold these fields to what
 * the {@code events} row actually accepts, and the rules read the same whether the event is being
 * created or updated - so {@link CreateEventRequest} and {@link UpdateEventRequest} carry the fields
 * under the same names and both implement this, and the rules are written once instead of twice.
 *
 * <p>Which of the two guards a caller asks for is the caller's own call: an insert asks for the
 * fields the row cannot be written without, an update does not, because an absent field there means
 * "leave the stored value alone" rather than "missing".
 */
public interface EventPayload {

    String getTitle();

    String getDescription();

    String getShortDesc();

    String getVenue();

    String getAddress();

    String getCity();

    String getEventFormat();

    String getTimezone();

    String getBannerUrl();

    String getThumbnailUrl();

    String getCategory();

    List<String> getTags();

    OnlineConfigRequest getOnlineConfig();

    default UUID getVenueId() { return null; }

    default JsonNode getSeatMap() { return null; }
}
