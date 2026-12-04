package com.garbigo.wallet.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Compares a name a person knows with the name Safaricom returns, without unmasking anything. Safaricom gives the first
 * name in full and hides most of the other names, for example "John M****** M******". A typed name fits when at least one
 * of its words is a name Safaricom gave in full, and every other word starts with the letter of a hidden name that has not
 * been used yet.
 */
public final class MaskedNameMatcher {

    private static final Pattern PLAIN = Pattern.compile("[^\\p{L}']+");
    private static final Pattern WITH_STARS = Pattern.compile("[^\\p{L}*']+");

    private MaskedNameMatcher() {
    }

    public static boolean fits(String typed, String first, String middle, String last) {
        List<String> wanted = words(typed, PLAIN);
        if (wanted.isEmpty()) {
            return false;
        }
        List<String> full = new ArrayList<>();
        List<Character> initials = new ArrayList<>();
        for (String part : new String[] {first, middle, last}) {
            for (String w : words(part, WITH_STARS)) {
                if (w.indexOf('*') >= 0) {
                    String letters = w.replace("*", "");
                    if (!letters.isEmpty()) {
                        initials.add(letters.charAt(0));
                    }
                } else {
                    full.add(w);
                }
            }
        }
        if (full.isEmpty()) {
            return false;
        }
        boolean firstFound = false;
        for (String w : wanted) {
            int at = full.indexOf(w);
            if (at >= 0) {
                full.remove(at);
                firstFound = true;
                continue;
            }
            int letter = initials.indexOf(w.charAt(0));
            if (letter < 0) {
                return false;
            }
            initials.remove(letter);
        }
        return firstFound;
    }

    private static List<String> words(String text, Pattern splitter) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        for (String w : splitter.split(text.toLowerCase(Locale.ROOT))) {
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return out;
    }
}
