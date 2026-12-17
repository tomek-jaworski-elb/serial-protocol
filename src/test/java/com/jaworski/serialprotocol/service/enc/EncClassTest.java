package com.jaworski.serialprotocol.service.enc;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class EncClassTest {

    /** A class without a row in the script's drawing tables would silently not be drawn. A name in ENC_NAME_ORDER is only a label. */
    @ParameterizedTest
    @EnumSource(EncClass.class)
    void theScriptDrawsEveryClassThatIsServed(EncClass served) throws Exception {
        String script = new ClassPathResource("static/js/common/enc-chart.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(script).contains(switch (served) {
            case SOUNDG -> "objects.SOUNDG"; // labels only
            case SEAARE -> "'SEAARE'"; // name only
            default -> "['" + served + (served.draws(S57Reader.POINT) ? "', enc" : "', {"); // ENC_SYMBOLS or ENC_SHAPES
        });
    }
}
