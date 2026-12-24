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

package software.amazon.awssdk.enhanced.dynamodb;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Shares matching lookup fixtures and custom converters.
 * <p>
 * A fixture stays in its declaring test when {@code converterFor} or the recorded calls differ.
 */
final class ConverterProviderTestSupport {

    private ConverterProviderTestSupport() {
    }

    /**
     * Writes the value with a {@code custom:} prefix.
     */
    private static AttributeValue customValue(Object value) {
        return AttributeValue.fromS("custom:" + value);
    }

    /**
     * Returns the text after the {@code custom:} prefix.
     */
    private static String readCustomValue(AttributeValue input) {
        String stored = input.s();
        if (stored != null && stored.startsWith("custom:")) {
            return stored.substring("custom:".length());
        }
        return stored;
    }

    /**
     * Application type with no default converter.
     * <p>
     * The value survives a round trip. Two instances with the same value are equal.
     */
    public static final class UnsupportedType {
        private final String value;

        public UnsupportedType() {
            this(null);
        }

        /**
         * Creates an unsupported value that carries the given text.
         */
        public UnsupportedType(String value) {
            this.value = value;
        }

        /**
         * Returns the text carried by this value.
         */
        public String value() {
            return value;
        }

        /**
         * Returns whether the other object is an unsupported value with the same text.
         */
        @Override
        public boolean equals(Object other) {
            return other instanceof UnsupportedType
                   && Objects.equals(value, ((UnsupportedType) other).value);
        }

        /**
         * Returns the hash of the carried text.
         */
        @Override
        public int hashCode() {
            return Objects.hashCode(value);
        }
    }

    /**
     * Converts {@link Object} to a string prefixed with {@code custom:}.
     */
    public static final class ObjectStringConverter implements AttributeConverter<Object> {

        public ObjectStringConverter() {
        }

        @Override
        public AttributeValue transformFrom(Object input) {
            return customValue(input);
        }

        @Override
        public Object transformTo(AttributeValue input) {
            return readCustomValue(input);
        }

        @Override
        public EnhancedType<Object> type() {
            return EnhancedType.of(Object.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    /**
     * Converts a string with a {@code custom:} prefix.
     */
    public static final class CustomStringConverter implements AttributeConverter<String> {

        public CustomStringConverter() {
        }

        @Override
        public AttributeValue transformFrom(String input) {
            return customValue(input);
        }

        @Override
        public String transformTo(AttributeValue input) {
            return readCustomValue(input);
        }

        @Override
        public EnhancedType<String> type() {
            return EnhancedType.of(String.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    /**
     * Converts {@link UnsupportedType} to a string prefixed with {@code custom:}.
     */
    public static final class UnsupportedStringConverter implements AttributeConverter<UnsupportedType> {

        public UnsupportedStringConverter() {
        }

        @Override
        public AttributeValue transformFrom(UnsupportedType input) {
            return customValue(input.value());
        }

        @Override
        public UnsupportedType transformTo(AttributeValue input) {
            return new UnsupportedType(readCustomValue(input));
        }

        @Override
        public EnhancedType<UnsupportedType> type() {
            return EnhancedType.of(UnsupportedType.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    /**
     * Converts an {@link ArrayList} of strings as a DynamoDB list.
     */
    public static final class ArrayListConverter implements AttributeConverter<ArrayList<String>> {

        public ArrayListConverter() {
        }

        @Override
        public AttributeValue transformFrom(ArrayList<String> input) {
            List<AttributeValue> values = new ArrayList<>();
            for (String member : input) {
                values.add(AttributeValue.fromS(member));
            }
            return AttributeValue.fromL(values);
        }

        @Override
        public ArrayList<String> transformTo(AttributeValue input) {
            ArrayList<String> result = new ArrayList<>();
            for (AttributeValue member : input.l()) {
                result.add(member.s());
            }
            return result;
        }

        @Override
        public EnhancedType<ArrayList<String>> type() {
            return new EnhancedType<ArrayList<String>>() {
            };
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.L;
        }
    }

    /**
     * Converts a {@link HashSet} of strings as a DynamoDB string set.
     */
    public static final class HashSetConverter implements AttributeConverter<HashSet<String>> {

        public HashSetConverter() {
        }

        @Override
        public AttributeValue transformFrom(HashSet<String> input) {
            return AttributeValue.fromSs(new ArrayList<>(input));
        }

        @Override
        public HashSet<String> transformTo(AttributeValue input) {
            return new HashSet<>(input.ss());
        }

        @Override
        public EnhancedType<HashSet<String>> type() {
            return new EnhancedType<HashSet<String>>() {
            };
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.SS;
        }
    }

    /**
     * Converts a {@link HashMap} of strings to integers as a DynamoDB map.
     */
    public static final class HashMapConverter implements AttributeConverter<HashMap<String, Integer>> {
        private static final EnhancedType<HashMap<String, Integer>> TYPE =
            new EnhancedType<HashMap<String, Integer>>() {
            };

        public HashMapConverter() {
        }

        @Override
        public AttributeValue transformFrom(HashMap<String, Integer> input) {
            Map<String, AttributeValue> values = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> entry : input.entrySet()) {
                values.put(entry.getKey(), AttributeValue.fromN(Integer.toString(entry.getValue())));
            }
            return AttributeValue.fromM(values);
        }

        @Override
        public HashMap<String, Integer> transformTo(AttributeValue input) {
            HashMap<String, Integer> result = new HashMap<>();
            for (Map.Entry<String, AttributeValue> entry : input.m().entrySet()) {
                result.put(entry.getKey(), Integer.valueOf(entry.getValue().n()));
            }
            return result;
        }

        @Override
        public EnhancedType<HashMap<String, Integer>> type() {
            return TYPE;
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.M;
        }
    }

    /**
     * Converts a {@link LinkedList} of strings as a DynamoDB list.
     */
    public static final class LinkedListConverter implements AttributeConverter<LinkedList<String>> {
        private static final EnhancedType<LinkedList<String>> TYPE = new EnhancedType<LinkedList<String>>() {
        };

        public LinkedListConverter() {
        }

        @Override
        public AttributeValue transformFrom(LinkedList<String> input) {
            List<AttributeValue> values = new ArrayList<>();
            for (String member : input) {
                values.add(AttributeValue.fromS(member));
            }
            return AttributeValue.fromL(values);
        }

        @Override
        public LinkedList<String> transformTo(AttributeValue input) {
            LinkedList<String> result = new LinkedList<>();
            for (AttributeValue member : input.l()) {
                result.add(member.s());
            }
            return result;
        }

        @Override
        public EnhancedType<LinkedList<String>> type() {
            return TYPE;
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.L;
        }
    }

    /**
     * Records each lookup and returns an object converter for {@link Object}.
     * <p>
     * Schema creation constructs the provider. {@link #current()} returns that instance.
     */
    public static final class ObjectProvider implements AttributeConverterProvider {
        private static final ThreadLocal<ObjectProvider> CURRENT = new ThreadLocal<>();
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();
        private final ObjectStringConverter converter = new ObjectStringConverter();

        public ObjectProvider() {
            CURRENT.set(this);
        }

        /**
         * Returns the provider the schema constructed on this thread.
         */
        public static ObjectProvider current() {
            return CURRENT.get();
        }

        /**
         * Drops the provider stored for this thread.
         */
        public static void reset() {
            CURRENT.remove();
        }

        /**
         * Returns the types this provider was asked to convert.
         */
        public List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (EnhancedType.of(Object.class).equals(enhancedType)) {
                return (AttributeConverter<T>) converter;
            }
            return null;
        }

        /**
         * Returns the object converter this provider supplies.
         */
        ObjectStringConverter converter() {
            return converter;
        }
    }

    /**
     * Records each lookup and returns no converter.
     */
    public static final class ReturningNullProvider implements AttributeConverterProvider {
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        public ReturningNullProvider() {
        }

        /**
         * Returns the types this provider was asked to convert.
         */
        public List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }

        @Override
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            return null;
        }
    }

    /**
     * Fails every lookup before another provider is called.
     */
    public static final class ThrowingProvider implements AttributeConverterProvider {

        public ThrowingProvider() {
        }

        @Override
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            throw new IllegalArgumentException(
                "Attribute converter provider failed while looking up " + enhancedType);
        }
    }

    /**
     * Records each lookup and returns a string converter for {@link UnsupportedType}.
     * <p>
     * Schema creation constructs the provider. {@link #current()} returns that instance.
     */
    public static final class UnsupportedTypeOnlyProvider implements AttributeConverterProvider {
        private static final ThreadLocal<UnsupportedTypeOnlyProvider> CURRENT = new ThreadLocal<>();
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        public UnsupportedTypeOnlyProvider() {
            CURRENT.set(this);
        }

        /**
         * Returns the provider the schema constructed on this thread.
         */
        public static UnsupportedTypeOnlyProvider current() {
            return CURRENT.get();
        }

        /**
         * Drops the provider stored for this thread.
         */
        public static void reset() {
            CURRENT.remove();
        }

        /**
         * Returns the types this provider was asked to convert.
         */
        public List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (EnhancedType.of(UnsupportedType.class).equals(enhancedType)) {
                return (AttributeConverter<T>) new UnsupportedStringConverter();
            }
            return null;
        }
    }

    /**
     * Records each lookup and returns a string converter for {@link UnsupportedType}.
     * <p>
     * The test constructs this provider and reads the recorded calls from that instance.
     */
    public static final class UnsupportedMemberProvider implements AttributeConverterProvider {
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        public UnsupportedMemberProvider() {
        }

        /**
         * Returns the types this provider was asked to convert.
         */
        public List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (EnhancedType.of(UnsupportedType.class).equals(enhancedType)) {
                return (AttributeConverter<T>) new UnsupportedStringConverter();
            }
            return null;
        }
    }
}
