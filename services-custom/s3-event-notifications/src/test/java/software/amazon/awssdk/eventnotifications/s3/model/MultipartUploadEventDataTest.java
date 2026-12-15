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

package software.amazon.awssdk.eventnotifications.s3.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import org.junit.jupiter.api.Test;

class MultipartUploadEventDataTest {

    @Test
    void readEvent_withMultipartUploadEventData_partUploaded_allFieldsPopulated() {
        String json = "{\n"
                      + "  \"Records\": [{\n"
                      + "    \"eventVersion\": \"2.7\",\n"
                      + "    \"eventSource\": \"aws:s3\",\n"
                      + "    \"awsRegion\": \"us-east-1\",\n"
                      + "    \"eventTime\": \"2024-06-15T12:00:00.000Z\",\n"
                      + "    \"eventName\": \"MultipartUpload:PartUploaded\",\n"
                      + "    \"userIdentity\": { \"principalId\": \"EXAMPLE\" },\n"
                      + "    \"requestParameters\": { \"sourceIPAddress\": \"127.0.0.1\" },\n"
                      + "    \"responseElements\": { \"x-amz-request-id\": \"REQ1\", \"x-amz-id-2\": \"ID2\" },\n"
                      + "    \"s3\": {\n"
                      + "      \"s3SchemaVersion\": \"1.0\",\n"
                      + "      \"configurationId\": \"mpuConfig\",\n"
                      + "      \"bucket\": {\n"
                      + "        \"name\": \"my-bucket\",\n"
                      + "        \"ownerIdentity\": { \"principalId\": \"OWNER\" },\n"
                      + "        \"arn\": \"arn:aws:s3:::my-bucket\"\n"
                      + "      },\n"
                      + "      \"object\": {\n"
                      + "        \"key\": \"my-object.txt\",\n"
                      + "        \"versionId\": \"v1\",\n"
                      + "        \"sequencer\": \"SEQ1\"\n"
                      + "      }\n"
                      + "    },\n"
                      + "    \"multipartUploadEventData\": {\n"
                      + "      \"uploadId\": \"UPLOAD1\",\n"
                      + "      \"partNumber\": 1,\n"
                      + "      \"partSize\": 5242880,\n"
                      + "      \"partETag\": \"abc123\"\n"
                      + "    }\n"
                      + "  }]\n"
                      + "}";

        S3EventNotification event = S3EventNotification.fromJson(json);

        assertThat(event.getRecords()).hasSize(1);
        S3EventNotificationRecord rec = event.getRecords().get(0);

        MultipartUploadEventData multipartUpload = rec.getMultipartUploadEventData();
        assertThat(multipartUpload).isNotNull();
        assertThat(multipartUpload.getUploadId()).isEqualTo("UPLOAD1");
        assertThat(multipartUpload.getPartNumber()).isEqualTo(1);
        assertThat(multipartUpload.getPartSize()).isEqualTo(5242880L);
        assertThat(multipartUpload.getPartETag()).isEqualTo("abc123");
    }

    @Test
    void readEvent_withMultipartUploadEventData_partCopied_allFieldsPopulated() {
        String json = "{\n"
                      + "  \"Records\": [{\n"
                      + "    \"eventVersion\": \"2.7\",\n"
                      + "    \"eventSource\": \"aws:s3\",\n"
                      + "    \"awsRegion\": \"eu-west-1\",\n"
                      + "    \"eventTime\": \"2024-06-15T12:00:00.000Z\",\n"
                      + "    \"eventName\": \"MultipartUpload:PartCopied\",\n"
                      + "    \"userIdentity\": { \"principalId\": \"EXAMPLE\" },\n"
                      + "    \"requestParameters\": { \"sourceIPAddress\": \"10.0.0.1\" },\n"
                      + "    \"responseElements\": { \"x-amz-request-id\": \"REQ2\", \"x-amz-id-2\": \"ID2\" },\n"
                      + "    \"s3\": {\n"
                      + "      \"s3SchemaVersion\": \"1.0\",\n"
                      + "      \"configurationId\": \"mpuConfig\",\n"
                      + "      \"bucket\": {\n"
                      + "        \"name\": \"my-bucket\",\n"
                      + "        \"ownerIdentity\": { \"principalId\": \"OWNER\" },\n"
                      + "        \"arn\": \"arn:aws:s3:::my-bucket\"\n"
                      + "      },\n"
                      + "      \"object\": {\n"
                      + "        \"key\": \"doc.pdf\",\n"
                      + "        \"versionId\": \"v2\",\n"
                      + "        \"sequencer\": \"SEQ2\"\n"
                      + "      }\n"
                      + "    },\n"
                      + "    \"multipartUploadEventData\": {\n"
                      + "      \"uploadId\": \"UPLOAD2\",\n"
                      + "      \"partNumber\": 2,\n"
                      + "      \"partSize\": 1048576,\n"
                      + "      \"partETag\": \"def456\"\n"
                      + "    }\n"
                      + "  }]\n"
                      + "}";

        S3EventNotification event = S3EventNotification.fromJson(json);
        S3EventNotificationRecord rec = event.getRecords().get(0);

        MultipartUploadEventData multipartUpload = rec.getMultipartUploadEventData();
        assertThat(multipartUpload).isNotNull();
        assertThat(multipartUpload.getUploadId()).isEqualTo("UPLOAD2");
        assertThat(multipartUpload.getPartNumber()).isEqualTo(2);
        assertThat(multipartUpload.getPartSize()).isEqualTo(1048576L);
        assertThat(multipartUpload.getPartETag()).isEqualTo("def456");
    }

    @Test
    void readEvent_withMultipartUploadEventData_aborted_uploadIdOnly() {
        String json = "{\n"
                      + "  \"Records\": [{\n"
                      + "    \"eventVersion\": \"2.7\",\n"
                      + "    \"eventSource\": \"aws:s3\",\n"
                      + "    \"awsRegion\": \"us-west-2\",\n"
                      + "    \"eventTime\": \"2024-06-15T12:00:00.000Z\",\n"
                      + "    \"eventName\": \"MultipartUpload:Aborted\",\n"
                      + "    \"userIdentity\": { \"principalId\": \"EXAMPLE\" },\n"
                      + "    \"requestParameters\": { \"sourceIPAddress\": \"127.0.0.1\" },\n"
                      + "    \"responseElements\": { \"x-amz-request-id\": \"REQ3\", \"x-amz-id-2\": \"ID3\" },\n"
                      + "    \"s3\": {\n"
                      + "      \"s3SchemaVersion\": \"1.0\",\n"
                      + "      \"configurationId\": \"mpuConfig\",\n"
                      + "      \"bucket\": {\n"
                      + "        \"name\": \"my-bucket\",\n"
                      + "        \"ownerIdentity\": { \"principalId\": \"OWNER\" },\n"
                      + "        \"arn\": \"arn:aws:s3:::my-bucket\"\n"
                      + "      },\n"
                      + "      \"object\": {\n"
                      + "        \"key\": \"report.csv\",\n"
                      + "        \"versionId\": \"v3\"\n"
                      + "      }\n"
                      + "    },\n"
                      + "    \"multipartUploadEventData\": {\n"
                      + "      \"uploadId\": \"UPLOAD3\"\n"
                      + "    }\n"
                      + "  }]\n"
                      + "}";

        S3EventNotification event = S3EventNotification.fromJson(json);
        S3EventNotificationRecord rec = event.getRecords().get(0);

        MultipartUploadEventData multipartUpload = rec.getMultipartUploadEventData();
        assertThat(multipartUpload).isNotNull();
        assertThat(multipartUpload.getUploadId()).isEqualTo("UPLOAD3");
        assertThat(multipartUpload.getPartNumber()).isNull();
        assertThat(multipartUpload.getPartSize()).isNull();
        assertThat(multipartUpload.getPartETag()).isNull();
    }

    @Test
    void readEvent_withMultipartUploadEventData_completeMultipartUpload_uploadIdOnly() {
        String json = "{\n"
                      + "  \"Records\": [{\n"
                      + "    \"eventVersion\": \"2.7\",\n"
                      + "    \"eventSource\": \"aws:s3\",\n"
                      + "    \"awsRegion\": \"us-west-2\",\n"
                      + "    \"eventTime\": \"2024-06-15T12:00:00.000Z\",\n"
                      + "    \"eventName\": \"ObjectCreated:CompleteMultipartUpload\",\n"
                      + "    \"userIdentity\": { \"principalId\": \"EXAMPLE\" },\n"
                      + "    \"requestParameters\": { \"sourceIPAddress\": \"127.0.0.1\" },\n"
                      + "    \"responseElements\": { \"x-amz-request-id\": \"REQ4\", \"x-amz-id-2\": \"ID4\" },\n"
                      + "    \"s3\": {\n"
                      + "      \"s3SchemaVersion\": \"1.0\",\n"
                      + "      \"configurationId\": \"mpuConfig\",\n"
                      + "      \"bucket\": {\n"
                      + "        \"name\": \"my-bucket\",\n"
                      + "        \"ownerIdentity\": { \"principalId\": \"OWNER\" },\n"
                      + "        \"arn\": \"arn:aws:s3:::my-bucket\"\n"
                      + "      },\n"
                      + "      \"object\": {\n"
                      + "        \"key\": \"video.mp4\",\n"
                      + "        \"size\": 6291456,\n"
                      + "        \"eTag\": \"ghi789-2\",\n"
                      + "        \"versionId\": \"v4\",\n"
                      + "        \"sequencer\": \"SEQ4\"\n"
                      + "      }\n"
                      + "    },\n"
                      + "    \"multipartUploadEventData\": {\n"
                      + "      \"uploadId\": \"UPLOAD4\"\n"
                      + "    }\n"
                      + "  }]\n"
                      + "}";

        S3EventNotification event = S3EventNotification.fromJson(json);
        S3EventNotificationRecord rec = event.getRecords().get(0);

        assertThat(rec.getS3().getObject().getSizeAsLong()).isEqualTo(6291456L);
        MultipartUploadEventData multipartUpload = rec.getMultipartUploadEventData();
        assertThat(multipartUpload).isNotNull();
        assertThat(multipartUpload.getUploadId()).isEqualTo("UPLOAD4");
        assertThat(multipartUpload.getPartNumber()).isNull();
        assertThat(multipartUpload.getPartSize()).isNull();
        assertThat(multipartUpload.getPartETag()).isNull();
    }

    @Test
    void readEvent_withoutMultipartUploadEventData_fieldIsNull() {
        String json = "{\n"
                      + "  \"Records\": [{\n"
                      + "    \"eventVersion\": \"2.5\",\n"
                      + "    \"eventSource\": \"aws:s3\",\n"
                      + "    \"awsRegion\": \"us-west-2\",\n"
                      + "    \"eventTime\": \"1970-01-01T00:00:00.000Z\",\n"
                      + "    \"eventName\": \"ObjectCreated:Put\",\n"
                      + "    \"userIdentity\": { \"principalId\": \"EXAMPLE\" },\n"
                      + "    \"requestParameters\": { \"sourceIPAddress\": \"127.0.0.1\" },\n"
                      + "    \"responseElements\": { \"x-amz-request-id\": \"REQ\", \"x-amz-id-2\": \"ID\" },\n"
                      + "    \"s3\": {\n"
                      + "      \"s3SchemaVersion\": \"1.0\",\n"
                      + "      \"configurationId\": \"testConfig\",\n"
                      + "      \"bucket\": {\n"
                      + "        \"name\": \"mybucket\",\n"
                      + "        \"ownerIdentity\": { \"principalId\": \"OWNER\" },\n"
                      + "        \"arn\": \"arn:aws:s3:::mybucket\"\n"
                      + "      },\n"
                      + "      \"object\": {\n"
                      + "        \"key\": \"test.txt\",\n"
                      + "        \"size\": 1024,\n"
                      + "        \"eTag\": \"etag\",\n"
                      + "        \"versionId\": \"vid\",\n"
                      + "        \"sequencer\": \"seq\"\n"
                      + "      }\n"
                      + "    }\n"
                      + "  }]\n"
                      + "}";

        S3EventNotification event = S3EventNotification.fromJson(json);
        S3EventNotificationRecord rec = event.getRecords().get(0);
        assertThat(rec.getMultipartUploadEventData()).isNull();
    }

    @Test
    void writeEvent_withMultipartUploadEventData_partSizeAboveIntegerRange_roundTrips() {
        long fiveGib = 5L * 1024 * 1024 * 1024;
        MultipartUploadEventData multipartUploadData =
            new MultipartUploadEventData("UPLOAD1", 10000, fiveGib, "abc123");

        S3EventNotificationRecord record = partUploadedRecord();
        record.setMultipartUploadEventData(multipartUploadData);

        String json = new S3EventNotification(Collections.singletonList(record)).toJson();
        assertThat(json).contains("\"partSize\":" + fiveGib);

        S3EventNotification parsed = S3EventNotification.fromJson(json);
        MultipartUploadEventData parsedMultipartUpload = parsed.getRecords().get(0).getMultipartUploadEventData();
        assertThat(parsedMultipartUpload).isEqualTo(multipartUploadData);
        assertThat(parsedMultipartUpload.getPartSize()).isEqualTo(fiveGib);
        assertThat(parsedMultipartUpload.getPartNumber()).isEqualTo(10000);
    }

    @Test
    void readEvent_withMultipartUploadEventData_partNumberOutOfRange_throwsIllegalArgumentException() {
        String json = "{\n"
                      + "  \"Records\": [{\n"
                      + "    \"eventName\": \"MultipartUpload:PartUploaded\",\n"
                      + "    \"multipartUploadEventData\": {\n"
                      + "      \"uploadId\": \"UPLOAD1\",\n"
                      + "      \"partNumber\": 2147483648\n"
                      + "    }\n"
                      + "  }]\n"
                      + "}";

        assertThatThrownBy(() -> S3EventNotification.fromJson(json))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("partNumber");
    }

    @Test
    void writeEvent_withMultipartUploadEventData_roundTrips() {
        MultipartUploadEventData multipartUploadData = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "abc123");

        S3EventNotificationRecord record = partUploadedRecord();
        record.setMultipartUploadEventData(multipartUploadData);

        S3EventNotification event = new S3EventNotification(Collections.singletonList(record));
        String json = event.toJson();

        assertThat(json).contains("\"multipartUploadEventData\"");
        assertThat(json).contains("\"uploadId\":\"UPLOAD1\"");
        assertThat(json).contains("\"partNumber\":1");
        assertThat(json).contains("\"partSize\":5242880");
        assertThat(json).contains("\"partETag\":\"abc123\"");

        // Round trip
        S3EventNotification parsed = S3EventNotification.fromJson(json);
        assertThat(parsed.getRecords().get(0).getMultipartUploadEventData()).isEqualTo(multipartUploadData);
    }

    @Test
    void writeEvent_withMultipartUploadEventData_uploadIdOnly_roundTrips() {
        MultipartUploadEventData multipartUploadData = new MultipartUploadEventData("UPLOAD3", null, null, null);

        S3EventNotificationRecord record = new S3EventNotificationRecord(
            "us-west-2",
            "MultipartUpload:Aborted",
            "aws:s3",
            "2024-06-15T12:00:00.000Z",
            "2.7",
            new RequestParameters("10.0.0.1"),
            new ResponseElements("ID3", "REQ3"),
            new S3(
                "mpuConfig",
                new S3Bucket("my-bucket", new UserIdentity("OWNER"), "arn:aws:s3:::my-bucket"),
                new S3Object("report.csv", null, null, "v3", null),
                "1.0"),
            new UserIdentity("EXAMPLE"));
        record.setMultipartUploadEventData(multipartUploadData);

        S3EventNotification event = new S3EventNotification(Collections.singletonList(record));
        String json = event.toJson();

        assertThat(json).contains("\"multipartUploadEventData\":{\"uploadId\":\"UPLOAD3\"}");
        assertThat(json).doesNotContain("\"partNumber\"");
        assertThat(json).doesNotContain("\"partSize\"");
        assertThat(json).doesNotContain("\"partETag\"");

        // Round trip
        S3EventNotification parsed = S3EventNotification.fromJson(json);
        MultipartUploadEventData parsedMultipartUpload = parsed.getRecords().get(0).getMultipartUploadEventData();
        assertThat(parsedMultipartUpload).isEqualTo(multipartUploadData);
        assertThat(parsedMultipartUpload.getPartNumber()).isNull();
        assertThat(parsedMultipartUpload.getPartSize()).isNull();
        assertThat(parsedMultipartUpload.getPartETag()).isNull();
    }

    @Test
    void writeEvent_withoutMultipartUploadEventData_fieldOmitted() {
        S3EventNotification event = new S3EventNotification(
            Collections.singletonList(new S3EventNotificationRecord(
                "us-west-2",
                "ObjectCreated:Put",
                "aws:s3",
                "1970-01-01T00:00:00.000Z",
                "2.5",
                new RequestParameters("127.0.0.1"),
                new ResponseElements("ID", "REQ"),
                new S3(
                    "testConfig",
                    new S3Bucket("mybucket", new UserIdentity("OWNER"), "arn:aws:s3:::mybucket"),
                    new S3Object("test.txt", 1024L, "etag", "vid", "seq"),
                    "1.0"),
                new UserIdentity("EXAMPLE"))));

        String json = event.toJson();
        assertThat(json).doesNotContain("multipartUploadEventData");
    }

    @Test
    void equalsAndHashCode_sameValues_areEqual() {
        MultipartUploadEventData data1 = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "abc123");
        MultipartUploadEventData data2 = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "abc123");
        assertThat(data1).isEqualTo(data2);
        assertThat(data1.hashCode()).isEqualTo(data2.hashCode());
    }

    @Test
    void equalsAndHashCode_differentValues_areNotEqual() {
        MultipartUploadEventData part1 = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "abc123");
        MultipartUploadEventData part2 = new MultipartUploadEventData("UPLOAD1", 2, 5242880L, "abc123");
        MultipartUploadEventData otherUpload = new MultipartUploadEventData("UPLOAD2", 1, 5242880L, "abc123");
        MultipartUploadEventData otherSize = new MultipartUploadEventData("UPLOAD1", 1, 1048576L, "abc123");
        MultipartUploadEventData otherETag = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "def456");
        MultipartUploadEventData uploadIdOnly = new MultipartUploadEventData("UPLOAD1", null, null, null);
        assertThat(part1).isNotEqualTo(part2);
        assertThat(part1).isNotEqualTo(otherUpload);
        assertThat(part1).isNotEqualTo(otherSize);
        assertThat(part1).isNotEqualTo(otherETag);
        assertThat(part1).isNotEqualTo(uploadIdOnly);
    }

    @Test
    void equalsAndHashCode_nullFields() {
        MultipartUploadEventData allNull = new MultipartUploadEventData(null, null, null, null);
        MultipartUploadEventData anotherAllNull = new MultipartUploadEventData(null, null, null, null);
        assertThat(allNull).isEqualTo(anotherAllNull);
        assertThat(allNull.hashCode()).isEqualTo(anotherAllNull.hashCode());
    }

    @Test
    void toString_containsAllFields() {
        MultipartUploadEventData data = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "abc123");
        assertThat(data.toString()).contains("MultipartUploadEventData");
        assertThat(data.toString()).contains("uploadId=UPLOAD1");
        assertThat(data.toString()).contains("partNumber=1");
        assertThat(data.toString()).contains("partSize=5242880");
        assertThat(data.toString()).contains("partETag=abc123");
    }

    @Test
    void prettyPrint_withMultipartUploadEventData_formatsCorrectly() {
        MultipartUploadEventData multipartUploadData = new MultipartUploadEventData("UPLOAD1", 1, 5242880L, "abc123");

        S3EventNotificationRecord record = partUploadedRecord();
        record.setMultipartUploadEventData(multipartUploadData);

        S3EventNotification event = new S3EventNotification(Collections.singletonList(record));
        String prettyJson = event.toJsonPretty();

        assertThat(prettyJson).contains("\"multipartUploadEventData\"");
        assertThat(prettyJson).contains("\"uploadId\" : \"UPLOAD1\"");
        assertThat(prettyJson).contains("\"partNumber\" : 1");
        assertThat(prettyJson).contains("\"partSize\" : 5242880");
        assertThat(prettyJson).contains("\"partETag\" : \"abc123\"");

        // Round trip from pretty JSON
        S3EventNotification parsed = S3EventNotification.fromJson(prettyJson);
        assertThat(parsed.getRecords().get(0).getMultipartUploadEventData()).isEqualTo(multipartUploadData);
    }

    private static S3EventNotificationRecord partUploadedRecord() {
        return new S3EventNotificationRecord(
            "us-east-1",
            "MultipartUpload:PartUploaded",
            "aws:s3",
            "2024-06-15T12:00:00.000Z",
            "2.7",
            new RequestParameters("127.0.0.1"),
            new ResponseElements("ID2", "REQ1"),
            new S3(
                "mpuConfig",
                new S3Bucket("my-bucket", new UserIdentity("OWNER"), "arn:aws:s3:::my-bucket"),
                new S3Object("my-object.txt", null, null, "v1", "SEQ1"),
                "1.0"),
            new UserIdentity("EXAMPLE"));
    }
}
