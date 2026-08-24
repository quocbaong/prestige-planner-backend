package com.prestigeplanner.ticket;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

final class CanonicalTicketLines {
    private CanonicalTicketLines() {}
    static List<TicketLine> normalize(List<TicketLine> input) {
        if (input == null || input.isEmpty()) throw new IllegalArgumentException("tickets must not be empty");
        Map<UUID, Integer> merged = new HashMap<>();
        for (TicketLine line : input) {
            if (line == null || line.ticketTypeId() == null || line.quantity() == null || line.quantity() <= 0) throw new IllegalArgumentException("Each ticket quantity must be greater than zero");
            int current=merged.getOrDefault(line.ticketTypeId(),0);
            if(line.quantity()>Integer.MAX_VALUE-current)throw new IllegalArgumentException("Ticket quantity is too large");
            merged.put(line.ticketTypeId(),current+line.quantity());
        }
        return merged.entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString))).map(e->new TicketLine(e.getKey(),e.getValue())).toList();
    }
    static String lineString(List<TicketLine> lines){return normalize(lines).stream().map(l->l.ticketTypeId().toString().toLowerCase(Locale.ROOT)+":"+l.quantity()).reduce((a,b)->a+","+b).orElse("");}
    static String issuanceHash(UUID registrationId,UUID eventId,List<TicketLine> lines){return sha256("tkt.v1|"+registrationId+"|"+eventId+"|"+lineString(lines));}
    private static String sha256(String value){try{byte[] d=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));StringBuilder b=new StringBuilder(64);for(byte x:d)b.append(String.format("%02x",x));return b.toString();}catch(Exception e){throw new IllegalStateException("Unable to hash issuance request",e);}}
}
