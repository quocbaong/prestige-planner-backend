package com.prestigeplanner.user.kyc;

import java.text.Normalizer;
import java.util.Locale;

public final class NameNormalizer {
    private NameNormalizer() {}
    public static String normalize(String name) {
        if (name == null) return "";
        return Normalizer.normalize(name.strip().toUpperCase(Locale.ROOT).replace('\u0110', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("(?U)\\s+", " ");
    }
}
