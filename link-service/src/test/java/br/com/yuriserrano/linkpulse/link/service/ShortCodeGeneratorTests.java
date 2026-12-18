package br.com.yuriserrano.linkpulse.link.service;

import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ShortCodeGeneratorTests {

    @Test
    void generatesEightAsciiAlphanumericCharacters() {
        ShortCodeGenerator generator = new ShortCodeGenerator();
        for (int i = 0; i < 100; i++) {
            assertThat(generator.generate()).matches("[A-Za-z0-9]{8}");
        }
    }

    @Test
    void drawsEachPositionFromAllSixtyTwoSymbolsIncludingRepeatedDraws() {
        ShortCodeGenerator generator = new ShortCodeGenerator(new Random() {
            private final int[] draws = {0, 25, 26, 51, 52, 61, 0, 0};
            private int index;

            @Override
            public int nextInt(int bound) {
                assertThat(bound).isEqualTo(62);
                return draws[index++];
            }
        });

        assertThat(generator.generate()).isEqualTo("AZaz09AA");
    }
}
