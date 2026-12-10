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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.gravitee.common.util.TemplatedValueHashMap;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReadOnlyMapTest {

    private final Map<String, Object> env = new HashMap<>(Map.of("key", "value"));
    private final Map<String, Object> source = new HashMap<>(Map.of("env", env));

    @SuppressWarnings("unchecked")
    private final Map<Object, Object> view = (Map<Object, Object>) ReadOnlyMap.wrap(source);

    @Test
    void should_read_through_the_source() {
        assertThat(view).hasSize(1).containsKey("env");
        assertThat(view.get("env")).isEqualTo(Map.of("key", "value"));
        assertThat(view.get("missing")).isNull();
    }

    @Test
    void should_refuse_writes() {
        assertThatThrownBy(() -> view.put("other", "changed")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> view.remove("env")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(view::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> view.entrySet().iterator().next().setValue("changed")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(source).containsOnlyKeys("env");
    }

    @Test
    @SuppressWarnings("unchecked")
    void should_refuse_writes_to_nested_maps_reached_by_iteration() {
        for (var entry : view.entrySet()) {
            var nested = (Map<Object, Object>) entry.getValue();
            assertThatThrownBy(() -> nested.put("key", "changed")).isInstanceOf(UnsupportedOperationException.class);
        }
        assertThat(env).containsEntry("key", "value");
    }

    @Test
    void should_resolve_templated_values_when_iterating() {
        var properties = new TemplatedValueHashMap();
        properties.put("host", "api.example.com");
        properties.put("url", "https://{{host}}/v1");

        assertThat(((Map<?, ?>) ReadOnlyMap.wrap(properties)).entrySet()).anySatisfy(entry -> {
            assertThat(entry.getKey()).isEqualTo("url");
            assertThat(entry.getValue()).isEqualTo("https://api.example.com/v1");
        });
    }
}
