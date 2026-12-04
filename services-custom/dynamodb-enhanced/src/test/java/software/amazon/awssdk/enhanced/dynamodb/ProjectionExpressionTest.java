package software.amazon.awssdk.enhanced.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.internal.ProjectionExpression;

public class ProjectionExpressionTest {

    private static final String NESTING_SEPARATOR = ".";
    private static final String PROJ_EXP_SEPARATOR = ",";

    private static final Map<String, String> EXPECTED_ATTRIBUTE_NAMES = new HashMap<>();

    static {
        EXPECTED_ATTRIBUTE_NAMES.put("#AMZN_MAPPED_attribute", "attribute");
        EXPECTED_ATTRIBUTE_NAMES.put("#AMZN_MAPPED_Attribute", "Attribute");
        EXPECTED_ATTRIBUTE_NAMES.put("#AMZN_MAPPED_firstiteminlist", "firstiteminlist");
        EXPECTED_ATTRIBUTE_NAMES.put("#AMZN_MAPPED_March_2021", "March-2021");
        EXPECTED_ATTRIBUTE_NAMES.put("#AMZN_MAPPED_Why_Make_This_An_Attribute_Name", "Why.Make-This*An:Attribute:Name");
    }

    @Test
    public void nullInputSetsStateCorrectly() {
        ProjectionExpression projectionExpression = ProjectionExpression.create(null);

        assertThat(projectionExpression.expressionAttributeNames()).isEmpty();
        assertThat(projectionExpression.projectionExpressionAsString()).isEmpty();
    }

    @Test
    public void emptyInputSetsStateCorrectly() {
        ProjectionExpression projectionExpression = ProjectionExpression.create(new ArrayList<>());

        assertThat(projectionExpression.expressionAttributeNames()).isEmpty();
        assertThat(projectionExpression.projectionExpressionAsString()).isEmpty();
    }

    @Test
    public void severalTopLevelAttributes_handledCorrectly() {
        List<NestedAttributeName> attributeNames = EXPECTED_ATTRIBUTE_NAMES.values()
                                                                           .stream()
                                                                           .map(NestedAttributeName::create)
                                                                           .collect(Collectors.toList());

        String expectedProjectionExpression = EXPECTED_ATTRIBUTE_NAMES.keySet()
                                                                      .stream()
                                                                      .collect(Collectors.joining(PROJ_EXP_SEPARATOR));

        assertProjectionExpression(attributeNames, EXPECTED_ATTRIBUTE_NAMES, expectedProjectionExpression);
    }

    @Test
    public void severalNestedAttributes_handledCorrectly() {
        List<NestedAttributeName> attributeNames = Arrays.asList(NestedAttributeName.create(
            EXPECTED_ATTRIBUTE_NAMES.values()
                                    .stream()
                                    .collect(Collectors.toList())));

        String expectedProjectionExpression = EXPECTED_ATTRIBUTE_NAMES.keySet()
                                                                      .stream()
                                                                      .collect(Collectors.joining(NESTING_SEPARATOR));

        assertProjectionExpression(attributeNames, EXPECTED_ATTRIBUTE_NAMES, expectedProjectionExpression);
    }

    @Test
    public void nonUniqueAttributeNames_AreCollapsed() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_attribute", "attribute");

        List<NestedAttributeName> attributeNames = Arrays.asList(
            NestedAttributeName.create("attribute", "attribute"),
            NestedAttributeName.create("attribute")
        );

        String expectedProjectionExpression = "#AMZN_MAPPED_attribute.#AMZN_MAPPED_attribute,#AMZN_MAPPED_attribute";

        assertProjectionExpression(attributeNames, expectedAttributeNames, expectedProjectionExpression);
    }

    @Test
    public void nonUniquePlaceholders_AreDisambiguated() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_0_attribute_03", "attribute-03");
        expectedAttributeNames.put("#AMZN_MAPPED_1_attribute_03", "attribute.03");
        expectedAttributeNames.put("#AMZN_MAPPED_2_attribute_03", "attribute:03");

        List<NestedAttributeName> attributeNames = Arrays.asList(
            NestedAttributeName.create("attribute-03", "attribute.03"),
            NestedAttributeName.create("attribute:03")
        );

        String expectedProjectionExpression = "#AMZN_MAPPED_0_attribute_03.#AMZN_MAPPED_1_attribute_03,"
                                              + "#AMZN_MAPPED_2_attribute_03";

        assertProjectionExpression(attributeNames, expectedAttributeNames, expectedProjectionExpression);
    }

    @Test
    public void listDereference_rootIndex_mapsBaseNameAndKeepsSuffixInExpression() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_tags", "tags");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("tags[0]")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_tags[0]");
    }

    @Test
    public void listDereference_nestedMapAndList_mapsBaseNamesAndKeepsSuffix() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_metadata", "metadata");
        expectedAttributeNames.put("#AMZN_MAPPED_values", "values");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("metadata", "values[1]")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_metadata.#AMZN_MAPPED_values[1]");
    }

    @Test
    public void listDereference_multipleIndexes_keepsRepeatedSuffix() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_values", "values");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("values[1][2]")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_values[1][2]");
    }

    @Test
    public void listDereference_listOfMapField_mapsBaseNamesAndKeepsSuffix() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_phoneNumbers", "phoneNumbers");
        expectedAttributeNames.put("#AMZN_MAPPED_type", "type");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("phoneNumbers[1]", "type")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_phoneNumbers[1].#AMZN_MAPPED_type");
    }

    @Test
    public void listDereference_hashPrefixedElement_isTreatedAsLiteralAttributeName() {
        // Supported form is create("phoneNumbers[1]", "type"). A "#type" element is a literal name "#type",
        // not an ExpressionAttributeNames alias (see issue #5603 sample vs NestedAttributeName Javadoc).
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_phoneNumbers", "phoneNumbers");
        expectedAttributeNames.put("#AMZN_MAPPED__type", "#type");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("phoneNumbers[1]", "#type")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_phoneNumbers[1].#AMZN_MAPPED__type");
    }

    @Test
    public void listDereference_specialCharacterBaseName_sanitizesPlaceholderOnly() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_March_2021", "March-2021");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("March-2021[0]")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_March_2021[0]");
    }

    @Test
    public void listDereference_reusesPlaceholderForSameBaseName() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_tags", "tags");

        // Non-overlapping paths (tags[0] and tags[1]); projecting tags with tags[0] is rejected by DynamoDB.
        List<NestedAttributeName> attributeNames = Arrays.asList(
            NestedAttributeName.create("tags[0]"),
            NestedAttributeName.create("tags[1]")
        );

        assertProjectionExpression(attributeNames,
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_tags[0],#AMZN_MAPPED_tags[1]");
    }

    @Test
    public void listDereference_disambiguateCollidingBaseNames() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_0_attr_1", "attr-1");
        expectedAttributeNames.put("#AMZN_MAPPED_1_attr_1", "attr.1");

        List<NestedAttributeName> attributeNames = Arrays.asList(
            NestedAttributeName.create("attr-1[0]"),
            NestedAttributeName.create("attr.1")
        );

        String expectedProjectionExpression = "#AMZN_MAPPED_0_attr_1[0],#AMZN_MAPPED_1_attr_1";

        assertProjectionExpression(attributeNames, expectedAttributeNames, expectedProjectionExpression);
    }

    // Passes on master: unicode digit indexes are not peeled and stay in the placeholder key.
    @Test
    public void listDereference_unicodeDigitIndex_isNotPeeled() {
        String arabicIndicThree = "a[٣]";
        Map<String, String> arabicExpected = new HashMap<>();
        arabicExpected.put("#AMZN_MAPPED_" + arabicIndicThree, arabicIndicThree);

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create(arabicIndicThree)),
                                   arabicExpected,
                                   "#AMZN_MAPPED_" + arabicIndicThree);

        String fullwidthOne = "a[１]";
        Map<String, String> fullwidthExpected = new HashMap<>();
        fullwidthExpected.put("#AMZN_MAPPED_" + fullwidthOne, fullwidthOne);

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create(fullwidthOne)),
                                   fullwidthExpected,
                                   "#AMZN_MAPPED_" + fullwidthOne);
    }

    // Passes on master: leading-zero indexes are not peeled and stay in the placeholder key.
    @Test
    public void listDereference_leadingZeros_isNotPeeled() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_a[007]", "a[007]");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("a[007]")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_a[007]");

        Map<String, String> doubleZeroExpected = new HashMap<>();
        doubleZeroExpected.put("#AMZN_MAPPED_a[00]", "a[00]");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("a[00]")),
                                   doubleZeroExpected,
                                   "#AMZN_MAPPED_a[00]");
    }

    // Passes on master: a multi-index suffix with leading zeros is not peeled.
    @Test
    public void listDereference_multiIndexWithLeadingZeros_isNotPeeled() {
        Map<String, String> expectedAttributeNames = new HashMap<>();
        expectedAttributeNames.put("#AMZN_MAPPED_values[1][007]", "values[1][007]");

        assertProjectionExpression(Collections.singletonList(NestedAttributeName.create("values[1][007]")),
                                   expectedAttributeNames,
                                   "#AMZN_MAPPED_values[1][007]");
    }

    private void assertProjectionExpression(List<NestedAttributeName> attributeNames,
                                            Map<String, String> expectedAttributeNames,
                                            String expectedProjectionExpression) {
        ProjectionExpression projectionExpression = ProjectionExpression.create(attributeNames);

        Map<String, String> expressionAttributeNames = projectionExpression.expressionAttributeNames();
        Optional<String> projectionExpressionString = projectionExpression.projectionExpressionAsString();

        assertThat(projectionExpressionString.get()).isEqualTo(expectedProjectionExpression);
        assertThat(expressionAttributeNames).isEqualTo(expectedAttributeNames);
    }
}
