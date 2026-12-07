/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.s3.mockserver.testarchive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

public final class Dimension<T> {
    private final String label;
    private final Function<T, String> valueName;
    private final List<T> values;

    private Dimension(String label, Function<T, String> valueName, List<T> values) {
        this.label = label;
        this.valueName = valueName;
        this.values = values;
    }

    public static <T> Dimension<T> of(String label, Function<T, String> valueName, List<T> values) {
        if (label == null || label.trim().isEmpty()) {
            throw new IllegalArgumentException("a dimension needs a label for its row names");
        }
        Objects.requireNonNull(valueName, "valueName");
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("dimension " + label + " lists no value; list at least one");
        }
        for (T value : values) {
            if (value == null) {
                throw new IllegalArgumentException("dimension " + label + " lists a null value");
            }
        }
        return new Dimension<>(label, valueName, Collections.unmodifiableList(new ArrayList<>(values)));
    }

    public String label() {
        return label;
    }

    public List<T> values() {
        return values;
    }

    public String name(T value) {
        return valueName.apply(value);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        Dimension<?> that = (Dimension<?>) o;
        return label.equals(that.label) && values.equals(that.values);
    }

    @Override
    public int hashCode() {
        int result = label.hashCode();
        result = 31 * result + values.hashCode();
        return result;
    }

    @Override
    public String toString() {
        return "Dimension[label=" + label + ", values=" + values + "]";
    }
}
