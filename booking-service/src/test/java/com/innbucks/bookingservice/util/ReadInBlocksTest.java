package com.innbucks.bookingservice.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** One block of a long list is in memory at a time, and none of it is read before the walk gets there. */
class ReadInBlocksTest {

    private final List<List<Integer>> read = new ArrayList<>();

    /** Three at a time; the elements 3, 4 and 5 are gone by the time they are read. */
    private ReadInBlocks<Integer, String> listOf(int keys) {
        return new ReadInBlocks<>(IntStream.range(0, keys).boxed().toList(), 3, block -> {
            read.add(List.copyOf(block));
            return block.stream().filter(i -> i < 3 || i > 5).map(i -> "#" + i).toList();
        });
    }

    @Test
    void theFirstBlock_isReadWhenItIsMade_andEachOtherWhenTheWalkReachesIt() {
        ReadInBlocks<Integer, String> list = listOf(11);
        assertThat(read).containsExactly(List.of(0, 1, 2));

        Iterator<String> walk = list.iterator();
        for (int i = 0; i < 3; i++) {
            walk.next();
        }
        assertThat(read).hasSize(1);
        assertThat(walk.next()).isEqualTo("#6");
        assertThat(read).containsExactly(List.of(0, 1, 2), List.of(3, 4, 5), List.of(6, 7, 8));
        walk.forEachRemaining(e -> { });
        assertThat(read).hasSize(4).last().isEqualTo(List.of(9, 10));
        assertThatThrownBy(walk::next).isInstanceOf(NoSuchElementException.class);
        assertThat(new ArrayList<>(list)).containsExactly("#0", "#1", "#2", "#6", "#7", "#8", "#9", "#10");
    }

    @Test
    void anEmptyList_andPrintingOne_readNothing() {
        assertThat(listOf(0)).isEmpty();
        assertThat(read).isEmpty();

        ReadInBlocks<Integer, String> list = listOf(11);
        assertThat(list).hasToString("11 elements, read 3 at a time");
        assertThat(read).hasSize(1);
    }
}
