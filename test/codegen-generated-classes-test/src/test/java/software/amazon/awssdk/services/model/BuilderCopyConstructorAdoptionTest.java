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

package software.amazon.awssdk.services.model;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonClient;
import software.amazon.awssdk.services.protocolrestjson.model.AllTypesRequest;
import software.amazon.awssdk.services.protocolrestjson.model.AllTypesResponse;
import software.amazon.awssdk.services.protocolrestjson.model.AllTypesUnionStructure;
import software.amazon.awssdk.services.protocolrestjson.model.SimpleStruct;
import software.amazon.awssdk.services.testutil.MockIdentityProviderUtil;

/**
 * The generated builder copy constructor takes list and map members straight from the model instead of routing them
 * through the fluent setter, which would deep-copy them again. That is sound only because of the properties asserted
 * here:
 *
 * <ul>
 *   <li>a collection reached through a built model is unmodifiable, at every level of nesting, whether the model was
 *       built by a caller or deserialized from a response;</li>
 *   <li>builder setters replace a collection field rather than mutating it, so setting a member on a builder obtained
 *       from {@code toBuilder()} cannot write through to the original model;</li>
 *   <li>a caller-supplied collection is still copied on the way in.</li>
 * </ul>
 */
@WireMockTest
public class BuilderCopyConstructorAdoptionTest {

    private static final String ALL_TYPES_RESPONSE =
        "{"
        + "\"SimpleList\":[\"a\",\"b\"],"
        + "\"MapOfStringToString\":{\"k\":\"v\"},"
        + "\"ListOfMaps\":[{\"nk\":\"nv\"}],"
        + "\"ListOfStructs\":[{\"StringMember\":\"s\"}],"
        + "\"MapOfStringToIntegerList\":{\"ints\":[1,2]},"
        + "\"ListOfListOfMapsOfStringToStruct\":[[{\"sk\":{\"StringMember\":\"deep\"}}]],"
        + "\"UnionMember\":{\"SimpleList\":[\"u\"]}"
        + "}";

    private ProtocolRestJsonClient client;

    @BeforeEach
    public void setup(WireMockRuntimeInfo wmRuntimeInfo) {
        client = ProtocolRestJsonClient.builder()
                                       .region(Region.US_WEST_2)
                                       .endpointOverride(URI.create(wmRuntimeInfo.getHttpBaseUrl()))
                                       .credentialsProvider(MockIdentityProviderUtil.mockIdentityProvider())
                                       .build();
    }

    @AfterEach
    public void teardown() {
        client.close();
    }

    @Test
    public void toBuilder_whenModelHasCollections_adoptsThemWithoutCopying() {
        AllTypesRequest original = request();

        AllTypesRequest roundTripped = original.toBuilder().build();

        assertThat(roundTripped.simpleList()).isSameAs(original.simpleList());
        assertThat(roundTripped.mapOfStringToString()).isSameAs(original.mapOfStringToString());
        assertThat(roundTripped.listOfMaps()).isSameAs(original.listOfMaps());
        assertThat(roundTripped.listOfStructs()).isSameAs(original.listOfStructs());
        assertThat(roundTripped).isEqualTo(original);
    }

    @Test
    public void toBuilder_whenModelHasUnsetCollections_keepsThemUnset() {
        AllTypesRequest original = AllTypesRequest.builder().stringMember("s").build();

        AllTypesRequest roundTripped = original.toBuilder().build();

        assertThat(roundTripped.hasSimpleList()).isFalse();
        assertThat(roundTripped.hasMapOfStringToString()).isFalse();
        assertThat(roundTripped).isEqualTo(original);
    }

    @Test
    public void toBuilder_whenUnionHasCollectionMember_keepsUnionType() {
        AllTypesUnionStructure original = AllTypesUnionStructure.fromSimpleList(Arrays.asList("u"));

        AllTypesUnionStructure roundTripped = original.toBuilder().build();

        assertThat(roundTripped.type()).isEqualTo(AllTypesUnionStructure.Type.SIMPLE_LIST);
        assertThat(roundTripped).isEqualTo(original);
    }

    @Test
    public void builtModel_whenBuiltByCaller_hasUnmodifiableCollections() {
        AllTypesRequest original = request();

        assertThatThrownBy(() -> original.simpleList().add("nope")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> original.mapOfStringToString().put("k", "v"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> original.listOfMaps().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> original.listOfMaps().get(0).put("k", "v"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> original.toBuilder().build().simpleList().add("nope"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    public void allTypes_whenResponseIsDeserialized_hasUnmodifiableCollectionsAtEveryLevel() {
        stubFor(post(urlPathEqualTo("/2016-03-11/allTypes"))
                    .willReturn(aResponse().withStatus(200).withBody(ALL_TYPES_RESPONSE)));

        AllTypesResponse response = client.allTypes(r -> { });

        assertThat(response.sdkHttpResponse().statusCode()).isEqualTo(200);
        assertThat(response.simpleList()).containsExactly("a", "b");
        assertThatThrownBy(() -> response.simpleList().add("nope")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> response.mapOfStringToString().put("k", "v"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> response.listOfMaps().add(Collections.emptyMap()))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> response.listOfMaps().get(0).put("k", "v"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> response.listOfStructs().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> response.mapOfStringToIntegerList().get("ints").add(3))
            .isInstanceOf(UnsupportedOperationException.class);
        List<Map<String, SimpleStruct>> inner = response.listOfListOfMapsOfStringToStruct().get(0);
        assertThatThrownBy(() -> inner.clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> inner.get(0).clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(inner.get(0).get("sk").stringMember()).isEqualTo("deep");

        assertThat(response.unionMember().type()).isEqualTo(AllTypesUnionStructure.Type.SIMPLE_LIST);
        assertThatThrownBy(() -> response.unionMember().simpleList().add("nope"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    public void allTypes_whenResponseIsRoundTripped_isEqualAndSharesCollections() {
        stubFor(post(urlPathEqualTo("/2016-03-11/allTypes"))
                    .willReturn(aResponse().withStatus(200).withBody(ALL_TYPES_RESPONSE)));
        AllTypesResponse response = client.allTypes(r -> { });

        AllTypesResponse roundTripped = response.toBuilder().build();

        assertThat(roundTripped).isEqualTo(response);
        assertThat(roundTripped.sdkHttpResponse()).isSameAs(response.sdkHttpResponse());
        assertThat(roundTripped.listOfListOfMapsOfStringToStruct()).isSameAs(response.listOfListOfMapsOfStringToStruct());
        assertThat(roundTripped.unionMember().type()).isEqualTo(AllTypesUnionStructure.Type.SIMPLE_LIST);
    }

    @Test
    public void setter_onDerivedBuilder_doesNotAffectOriginalModel() {
        AllTypesRequest original = request();

        AllTypesRequest modified = original.toBuilder()
                                           .simpleList("replaced")
                                           .mapOfStringToString(new HashMap<>())
                                           .build();

        assertThat(modified.simpleList()).containsExactly("replaced");
        assertThat(modified.mapOfStringToString()).isEmpty();
        assertThat(original.simpleList()).containsExactly("a", "b");
        assertThat(original.mapOfStringToString()).containsEntry("k", "v");
    }

    @Test
    public void setter_whenCallerMutatesCollectionAfterBuild_modelIsUnchanged() {
        List<String> callerList = new ArrayList<>(Arrays.asList("a", "b"));
        Map<String, String> callerMap = new HashMap<>();
        callerMap.put("k", "v");

        AllTypesRequest built = AllTypesRequest.builder()
                                               .simpleList(callerList)
                                               .mapOfStringToString(callerMap)
                                               .build();
        callerList.add("added-after-build");
        callerMap.put("added", "after-build");

        assertThat(built.simpleList()).containsExactly("a", "b");
        assertThat(built.mapOfStringToString()).containsOnlyKeys("k");
        AllTypesRequest roundTripped = built.toBuilder().build();
        assertThat(roundTripped.simpleList()).containsExactly("a", "b");
        assertThat(roundTripped.mapOfStringToString()).containsOnlyKeys("k");
    }

    @Test
    public void setter_whenCallerMutatesCollectionAfterSet_builtModelIsUnchanged() {
        List<String> callerList = new ArrayList<>(Arrays.asList("a", "b"));

        AllTypesRequest.Builder builder = AllTypesRequest.builder().simpleList(callerList);
        callerList.add("added-after-set");

        assertThat(builder.build().simpleList()).containsExactly("a", "b");
    }

    private static AllTypesRequest request() {
        Map<String, String> map = new HashMap<>();
        map.put("k", "v");

        Map<String, String> nested = new HashMap<>();
        nested.put("nk", "nv");

        return AllTypesRequest.builder()
                              .simpleList("a", "b")
                              .mapOfStringToString(map)
                              .listOfMaps(Arrays.asList(nested))
                              .listOfStructs(SimpleStruct.builder().stringMember("s").build())
                              .build();
    }
}
