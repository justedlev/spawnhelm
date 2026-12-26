package io.github.justedlev.spawnkeeper.download;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseChangesTest {

    /**
     * The format of release-please.
     */
    @Test
    void removesMarkupAndReferences() {
        String text = """
                ## [1.2.0](https://github.com/a/b/compare/v1.1.0...v1.2.0) (2026-12-26)\r


                ### 🚀 Features

                * add a button ([#198](https://github.com/a/b/issues/198)) ([44a6835](https://github.com/a/b/commit/44)), refs [#174](https://github.com/a/b/issues/174)
                * **ui:** show `run.sh` (again) ([7a5ed98](https://github.com/a/b/commit/7a)), closes [#1](https://a/1) [#2](https://a/2)

                ### 🐛 Bug Fixes

                * read the [guide](https://example.org/guide)
                """;
        assertEquals(
                """
                        1.2.0 (2026-12-26)

                        Features

                        • add a button
                        • ui: show run.sh (again)

                        Bug Fixes

                        • read the guide""", ReleaseChanges.plainText(text)
        );
    }

    @Test
    void keepsPlainText() {
        assertEquals("", ReleaseChanges.plainText(""));
        assertEquals("Fixes a crash [rare] (Linux)", ReleaseChanges.plainText("Fixes a crash [rare] (Linux)\n"));
    }

    @Test
    void shortensEndlessText() {
        assertTrue(ReleaseChanges.plainText("[(".repeat(1_000_000)).length() <= 20_000);
    }
}
