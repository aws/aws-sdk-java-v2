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

package software.amazon.awssdk.enhanced.dynamodb.mapper.testbeans;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;

/**
 * A bean that is mutually (not self-) recursive with {@link MutuallyRecursiveChildBean}: this class references the
 * other, and that other class references this one back, with no class referencing itself directly.
 */
@DynamoDbBean
public class MutuallyRecursiveParentBean {
    private String id;
    private MutuallyRecursiveChildBean child;

    @DynamoDbPartitionKey
    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public MutuallyRecursiveChildBean getChild() {
        return child;
    }

    public void setChild(MutuallyRecursiveChildBean child) {
        this.child = child;
    }
}
