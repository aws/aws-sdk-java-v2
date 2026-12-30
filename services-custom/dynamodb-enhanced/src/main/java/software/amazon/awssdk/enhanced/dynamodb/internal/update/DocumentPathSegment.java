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

package software.amazon.awssdk.enhanced.dynamodb.internal.update;

import java.util.Objects;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.Validate;

/**
 * One segment of a DynamoDB document path used for update-expression overlap detection: either a map attribute name or a
 * list index.
 */
@SdkInternalApi
abstract class DocumentPathSegment {

    private DocumentPathSegment() {
    }

    static DocumentPathSegment mapKey(String name) {
        return new MapKey(name);
    }

    static DocumentPathSegment listIndex(int index) {
        return new ListIndex(index);
    }

    static final class MapKey extends DocumentPathSegment {
        private final String name;

        private MapKey(String name) {
            this.name = Validate.paramNotNull(name, "name");
        }

        String name() {
            return name;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MapKey)) {
                return false;
            }
            return name.equals(((MapKey) o).name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return ToString.builder("MapKey").add("name", name).build();
        }
    }

    static final class ListIndex extends DocumentPathSegment {
        private final int index;

        private ListIndex(int index) {
            Validate.isTrue(index >= 0, "List index must be non-negative");
            this.index = index;
        }

        int index() {
            return index;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ListIndex)) {
                return false;
            }
            return index == ((ListIndex) o).index;
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(index);
        }

        @Override
        public String toString() {
            return ToString.builder("ListIndex").add("index", index).build();
        }
    }
}
