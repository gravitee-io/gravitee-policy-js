/*
 * Copyright © 2015 The Gravitee team (http://gravitee.io)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.gravitee.policy.js.bindings;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only view that reads through the source map's get(), so templated values are still resolved, one key at a time.
 */
final class ReadOnlyMap extends AbstractMap<Object, Object> {

    private final Map<?, ?> source;

    private ReadOnlyMap(Map<?, ?> source) {
        this.source = source;
    }

    static Object wrap(Object value) {
        return value instanceof Map<?, ?> map ? new ReadOnlyMap(map) : value;
    }

    @Override
    public Object get(Object key) {
        return wrap(source.get(key));
    }

    @Override
    public boolean containsKey(Object key) {
        return source.containsKey(key);
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<Object, Object>> iterator() {
                var keys = source.keySet().iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return keys.hasNext();
                    }

                    @Override
                    public Entry<Object, Object> next() {
                        return new ReadOnlyEntry(keys.next());
                    }
                };
            }

            @Override
            public int size() {
                return source.size();
            }
        };
    }

    // The value is read on access, so listing the keys never resolves a templated value
    private final class ReadOnlyEntry implements Entry<Object, Object> {

        private final Object key;

        private ReadOnlyEntry(Object key) {
            this.key = key;
        }

        @Override
        public Object getKey() {
            return key;
        }

        @Override
        public Object getValue() {
            return get(key);
        }

        @Override
        public Object setValue(Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Entry<?, ?> entry && Objects.equals(key, entry.getKey()) && Objects.equals(getValue(), entry.getValue());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(key) ^ Objects.hashCode(getValue());
        }
    }
}
