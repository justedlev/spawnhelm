package io.github.justedlev.spawnkeeper.ui;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerCellTest {

    @ParameterizedTest
    @CsvSource({
            "Survival, S", "survival world, SW", "Server 12, S1", "my-old_server, MO", "'  [Test] Мир ', TМ",
            "мир, М", "\uD83D\uDE00 , \uD83D\uDE00", "'!?', !", "'', ''"
    })
    void shortensName(String name, String initials) {
        assertEquals(initials, ServerCell.initials(name));
    }
}
