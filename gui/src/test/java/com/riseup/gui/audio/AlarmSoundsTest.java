package com.riseup.gui.audio;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Every tone offered in the pickers must ship a playable resource and round-trip key ↔ label. */
class AlarmSoundsTest {
    @Test void everyListedToneHasAWavResource() {
        assertThat(AlarmSounds.all()).isNotEmpty();
        for (var o : AlarmSounds.all()) {
            String path = AlarmSounds.resourcePath(o.key());
            if (!"Standard".equals(o.category())) {            // standard tones are synthesised at runtime
                assertThat(AlarmSounds.class.getResource(path)).as("missing " + path).isNotNull();
            }
        }
    }

    @Test void categoriesPartitionTheCatalogue() {
        int total = AlarmSounds.modern().size() + AlarmSounds.library().size() + AlarmSounds.imported().size()
                + AlarmSounds.standard().size();
        assertThat(total).isEqualTo(AlarmSounds.all().size());
        assertThat(AlarmSounds.modern()).hasSize(17);
        Set<String> keys = new HashSet<>();
        AlarmSounds.all().forEach(o -> assertThat(keys.add(o.key())).as("duplicate " + o.key()).isTrue());
    }

    @Test void lookupsRoundTripAndFallBackToClassic() {
        for (var o : AlarmSounds.all()) {
            assertThat(AlarmSounds.keyOfLabel(o.label())).isEqualTo(o.key());
            assertThat(AlarmSounds.keyOfLabel(AlarmSounds.display(o))).isEqualTo(o.key());
            assertThat(AlarmSounds.labelOf(o.key().toUpperCase())).isEqualTo(o.label());
        }
        assertThat(AlarmSounds.ofKey(null).key()).isEqualTo("classic");
        assertThat(AlarmSounds.ofKey("no-such-tone").key()).isEqualTo("classic");
        assertThat(AlarmSounds.keyOfLabel(null)).isEqualTo("classic");
        assertThat(AlarmSounds.keyOfLabel("Nope")).isEqualTo("classic");
    }
}
