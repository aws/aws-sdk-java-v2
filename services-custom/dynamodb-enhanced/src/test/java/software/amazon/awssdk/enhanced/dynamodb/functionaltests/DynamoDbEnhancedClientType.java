package software.amazon.awssdk.enhanced.dynamodb.functionaltests;

/**
 * Identifies the DynamoDB Enhanced Client mode used by parameterized table operation tests. The values distinguish
 * operations performed through synchronous clients from operations performed through asynchronous clients.
 */
public enum DynamoDbEnhancedClientType {
    SYNC,
    ASYNC
}
