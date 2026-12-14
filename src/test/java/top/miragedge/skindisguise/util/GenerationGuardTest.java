package top.miragedge.skindisguise.util;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 代号守卫：异步结果只有在代号未变时才允许写回。
 * 这是「快速换戴不被迟到结果覆盖」的核心不变式。
 */
class GenerationGuardTest {

    private final GenerationGuard guard = new GenerationGuard();
    private final UUID id = UUID.randomUUID();

    @Test
    void nextAdvancesAndInvalidatesPreviousGeneration() {
        long first = guard.next(id);
        assertTrue(guard.isCurrent(id, first));

        long second = guard.next(id);
        assertFalse(guard.isCurrent(id, first));
        assertTrue(guard.isCurrent(id, second));
    }

    @Test
    void unknownPlayerIsNeverCurrent() {
        assertFalse(guard.isCurrent(id, 1L));
    }

    @Test
    void clearMakesPendingGenerationStale() {
        long generation = guard.next(id);
        guard.clear(id);
        assertFalse(guard.isCurrent(id, generation));
    }

    @Test
    void generationsArePerPlayer() {
        UUID other = UUID.randomUUID();
        long mine = guard.next(id);
        long theirs = guard.next(other);
        assertTrue(guard.isCurrent(id, mine));
        assertTrue(guard.isCurrent(other, theirs));
        guard.next(id);
        assertTrue(guard.isCurrent(other, theirs));
    }
}
