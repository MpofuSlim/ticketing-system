package com.innbucks.bookingservice.util;

import java.util.AbstractCollection;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Function;

/**
 * A long list whose elements are read a block at a time while it is walked, so
 * however long it is, one block of it is in memory. Written out as JSON it is
 * an ordinary array.
 *
 * <p>The first block is read when the list is made: what stops a list from
 * being read at all is then an ordinary error, before the answer has started.
 * One that comes later leaves the answer unfinished
 * ({@code UnfinishedJsonConfig}).
 *
 * @param <K> what an element is read by
 */
public final class ReadInBlocks<K, T> extends AbstractCollection<T> {

    private final List<K> keys;
    private final int blockSize;
    private final Function<List<K>, List<T>> read;
    private final List<T> first;

    public ReadInBlocks(List<K> keys, int blockSize, Function<List<K>, List<T>> read) {
        this.keys = keys;
        this.blockSize = blockSize;
        this.read = read;
        this.first = keys.isEmpty() ? List.of() : read.apply(block(0));
    }

    private List<K> block(int from) {
        return keys.subList(from, Math.min(keys.size(), from + blockSize));
    }

    @Override
    public int size() {
        return keys.size();
    }

    /** Without its elements: printing them would read them all. */
    @Override
    public String toString() {
        return keys.size() + " elements, read " + blockSize + " at a time";
    }

    @Override
    public Iterator<T> iterator() {
        return new Iterator<>() {
            private Iterator<T> block = first.iterator();
            private int next = blockSize;

            @Override
            public boolean hasNext() {
                while (!block.hasNext() && next < keys.size()) {
                    block = read.apply(block(next)).iterator();
                    next += blockSize;
                }
                return block.hasNext();
            }

            @Override
            public T next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                return block.next();
            }
        };
    }
}
