package com.riseup.prefs;

import com.riseup.error.ValidationFailedException;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** F06: any 7–15 digit number (optional +) is accepted however it is formatted; everything else is rejected. */
class PhoneNumberProperties {

    @Provide Arbitrary<String> digits() {
        return Arbitraries.strings().numeric().ofMinLength(7).ofMaxLength(15);
    }

    /** Inserts random human separators (spaces, dashes, dots, parentheses) between digits. */
    private static String decorate(String digits, long seed) {
        java.util.Random r = new java.util.Random(seed);
        String[] seps = {"", "", " ", "-", ".", "(", ")"};
        StringBuilder sb = new StringBuilder();
        for (char c : digits.toCharArray()) sb.append(seps[r.nextInt(seps.length)]).append(c);
        return sb.toString();
    }

    @Property
    void formattedNumbersNormaliseToTheirDigits(@ForAll("digits") String digits, @ForAll boolean plus, @ForAll long seed) {
        String expected = (plus ? "+" : "") + digits;
        assertThat(PreferencesService.normalizePhone((plus ? "+" : "") + decorate(digits, seed))).isEqualTo(expected);
    }

    @Property
    void tooShortOrTooLongNumbersAreRejected(@ForAll("badLengths") String digits) {
        assertThatThrownBy(() -> PreferencesService.normalizePhone(digits))
                .isInstanceOf(ValidationFailedException.class).hasMessageContaining("valid phone number");
    }

    @Provide Arbitrary<String> badLengths() {
        return Arbitraries.oneOf(Arbitraries.strings().numeric().ofMinLength(0).ofMaxLength(6),
                Arbitraries.strings().numeric().ofMinLength(16).ofMaxLength(30));
    }

    @Property
    void arbitraryTextNeverCrashesAndNeverReturnsLetters(@ForAll String raw) {
        try {
            String n = PreferencesService.normalizePhone(raw);
            assertThat(n).matches("\\+?[0-9]{7,15}");
        } catch (ValidationFailedException expected) {
            // documented rejection
        }
    }
}
