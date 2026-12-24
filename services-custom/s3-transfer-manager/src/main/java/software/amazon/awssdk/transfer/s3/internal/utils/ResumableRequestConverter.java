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

package software.amazon.awssdk.transfer.s3.internal.utils;

import static software.amazon.awssdk.core.FileTransformerConfiguration.FailureBehavior.LEAVE;
import static software.amazon.awssdk.core.FileTransformerConfiguration.FileWriteOption.WRITE_TO_POSITION;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.MULTIPART_DOWNLOAD_RESUME_CONTEXT;
import static software.amazon.awssdk.transfer.s3.internal.utils.FileUtils.fileNotModified;

import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.FileTransformerConfiguration;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadUtils;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.utils.ContentRangeParser;
import software.amazon.awssdk.utils.LogSanitizer;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.Pair;

@SdkInternalApi
public final class ResumableRequestConverter {
    private static final Logger log = Logger.loggerFor(S3TransferManager.class);
    private static final List<String> HEADERS_REMOVED_FROM_HEAD = Arrays.asList(
        "Range", "If-Match", "If-None-Match", "If-Modified-Since", "If-Unmodified-Since", "x-amz-checksum-mode");

    private ResumableRequestConverter() {
    }

    /**
     * How a paused download is resumed.
     */
    public enum ResumeAction {
        /**
         * The destination file already holds every requested byte, so the download completes without a GET.
         */
        COMPLETE,

        /**
         * The remaining bytes are fetched with one range GET and written after the bytes already in the destination file.
         */
        CONTINUE_RANGE,

        /**
         * The parts that the {@link MultipartDownloadResumeContext} does not list as completed are fetched.
         */
        CONTINUE_PARTS,

        /**
         * The object is downloaded again from the beginning.
         */
        RESTART
    }

    /**
     * Returns the mutation that fills the builder of the HeadObject request sent before {@code getObjectRequest} is resumed.
     * The request gets the bucket, key, version ID, SSE-C fields, request payer, expected bucket owner and override
     * configuration of {@code getObjectRequest}, without the range, part number, conditions and checksum mode, so the response
     * describes the whole object, and without the execution attributes, which configure the GET, such as the file the
     * CRT-based client writes the response body to.
     */
    public static Consumer<HeadObjectRequest.Builder> headObjectRequestMutation(GetObjectRequest getObjectRequest) {
        return b -> {
            b.bucket(getObjectRequest.bucket())
                .key(getObjectRequest.key())
                .versionId(getObjectRequest.versionId())
                .sseCustomerAlgorithm(getObjectRequest.sseCustomerAlgorithm())
                .sseCustomerKey(getObjectRequest.sseCustomerKey())
                .sseCustomerKeyMD5(getObjectRequest.sseCustomerKeyMD5())
                .requestPayer(getObjectRequest.requestPayerAsString())
                .expectedBucketOwner(getObjectRequest.expectedBucketOwner());
            getObjectRequest.overrideConfiguration()
                            .ifPresent(o -> b.overrideConfiguration(headObjectOverrideConfiguration(o)));
        };
    }

    private static AwsRequestOverrideConfiguration headObjectOverrideConfiguration(
        AwsRequestOverrideConfiguration overrideConfiguration) {
        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.putAll(overrideConfiguration.headers());
        HEADERS_REMOVED_FROM_HEAD.forEach(headers::remove);
        Map<String, List<String>> rawQueryParameters = new HashMap<>(overrideConfiguration.rawQueryParameters());
        rawQueryParameters.remove("partNumber");
        return overrideConfiguration.toBuilder()
                                    .headers(headers)
                                    .rawQueryParameters(rawQueryParameters)
                                    .executionAttributes(ExecutionAttributes.builder().build())
                                    .build();
    }

    /**
     * Decides how to resume a paused download from the HeadObject response for its object. A download that completed
     * individual parts can only continue with the remaining parts; any other download wrote the destination file in order from
     * its first byte, because a multipart download requests part 2 and later only after part 1 is written.
     *
     * @param canContinueParts whether the client can write the remaining parts at their own offsets, which the CRT-based
     *     client cannot because it only appends to the destination file
     */
    public static ResumeAction resumeAction(ResumableFileDownload resumableFileDownload,
                                            HeadObjectResponse headObjectResponse,
                                            boolean canContinueParts) {
        DownloadFileRequest downloadRequest = resumableFileDownload.downloadFileRequest();
        GetObjectRequest getObjectRequest = downloadRequest.getObjectRequest();
        // partNumber and Range cannot coexist, S3 rejects with 400 InvalidRequest, so a part download is restarted.
        if (getObjectRequest.partNumber() != null || isObjectOrFileModified(resumableFileDownload, headObjectResponse)) {
            return ResumeAction.RESTART;
        }

        long bytesTransferred = resumableFileDownload.bytesTransferred();
        Long objectSize = headObjectResponse.contentLength();
        Long fileLength = objectSize == null ? null : fileLength(getObjectRequest.range(), objectSize);
        if (fileLength == null || bytesTransferred > fileLength) {
            log.debug(() -> LogSanitizer.escapeControlCharacters(String.format(
                "The paused download cannot be continued from the %d bytes in the destination file, for the range '%s' of an "
                + "object of %s bytes. The SDK will download the S3 object from the beginning.",
                bytesTransferred, getObjectRequest.range(), objectSize)));
            return ResumeAction.RESTART;
        }

        MultipartDownloadResumeContext resumeContext =
            MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest).orElse(null);
        if ((resumeContext != null && !resumeContext.completedParts().isEmpty())
            || !resumableFileDownload.completedParts().isEmpty()) {
            return partsResumeAction(resumeContext, canContinueParts);
        }

        if (bytesTransferred < fileLength) {
            return ResumeAction.CONTINUE_RANGE;
        }
        if (Files.isRegularFile(downloadRequest.destination())) {
            log.debug(() -> "The destination file already holds every requested byte, so the download is complete.");
            return ResumeAction.COMPLETE;
        }
        return ResumeAction.RESTART;
    }

    /**
     * Decides how to resume a download that completed individual parts, which wrote each part at its own offset, so the
     * destination file can have gaps.
     */
    private static ResumeAction partsResumeAction(MultipartDownloadResumeContext resumeContext, boolean canContinueParts) {
        String reason;
        if (!canContinueParts) {
            reason = "the client can only append to the destination file";
        } else if (resumeContext == null || resumeContext.completedParts().isEmpty()) {
            reason = "the resume context that records them is not available, for example because the ResumableFileDownload "
                     + "was serialized";
        } else if (resumeContext.totalParts() == null) {
            reason = "the number of parts of the object is not known";
        } else {
            return ResumeAction.CONTINUE_PARTS;
        }
        log.debug(() -> "The paused download had completed individual parts, but " + reason + ". The SDK will download the "
                        + "S3 object from the beginning.");
        return ResumeAction.RESTART;
    }

    /**
     * Builds the {@link DownloadFileRequest} and {@link AsyncResponseTransformer} that resume a paused download as
     * {@code resumeAction} describes.
     *
     * @param resumeAction the action returned by {@link #resumeAction}, other than {@link ResumeAction#COMPLETE}
     */
    public static Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>>
        toDownloadFileRequestAndTransformer(ResumableFileDownload resumableFileDownload,
                                            HeadObjectResponse headObjectResponse,
                                            DownloadFileRequest originalDownloadRequest,
                                            ResumeAction resumeAction) {
        switch (resumeAction) {
            case CONTINUE_PARTS:
                return resumeRemainingParts(resumableFileDownload, originalDownloadRequest);
            case CONTINUE_RANGE:
                return resumeWithRangeGet(resumableFileDownload, headObjectResponse, originalDownloadRequest);
            case RESTART:
                DownloadFileRequest newDownloadFileRequest =
                    newDownloadFileRequest(originalDownloadRequest, originalDownloadRequest.getObjectRequest(),
                                           headObjectResponse);
                return Pair.of(newDownloadFileRequest, fileAsyncResponseTransformer(newDownloadFileRequest));
            default:
                throw new IllegalArgumentException("Unexpected resume action: " + resumeAction);
        }
    }

    private static Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>>
        resumeRemainingParts(ResumableFileDownload resumableFileDownload, DownloadFileRequest originalDownloadRequest) {
        log.debug(() -> "The paused download was performed with part GET, now resuming download of remaining parts");
        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
            AsyncResponseTransformer.toFile(originalDownloadRequest.destination(),
                                            FileTransformerConfiguration.builder()
                                                                        .fileWriteOption(WRITE_TO_POSITION)
                                                                        .position(0L)
                                                                        .failureBehavior(LEAVE)
                                                                        .build());
        // The resumed download records the parts it completes in its resume context, which must not change the token.
        DownloadFileRequest newDownloadFileRequest = withResumeContextCopy(originalDownloadRequest);
        return Pair.of(attachIfMatch(newDownloadFileRequest, resumableFileDownload), responseTransformer);
    }

    /**
     * Resumes the paused download by fetching the remaining bytes with one range GET. The range starts
     * {@code bytesTransferred} bytes past the start of the original range (or of the object, without one), and its bytes are
     * written to the destination file at offset {@code bytesTransferred}. That is only correct when the paused download wrote
     * the file in order: a single GET (a non-multipart client, or a user range), or a multipart download paused before its
     * first part completed. Tokens with completed parts are handled before this is called.
     */
    private static Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>>
        resumeWithRangeGet(ResumableFileDownload resumableFileDownload,
                           HeadObjectResponse headObjectResponse,
                           DownloadFileRequest originalDownloadRequest) {
        GetObjectRequest getObjectRequest = originalDownloadRequest.getObjectRequest();
        log.debug(() -> "The paused download was performed with range GET, now resuming download of remaining bytes.");
        DownloadFileRequest newDownloadFileRequest = resumedDownloadFileRequest(resumableFileDownload,
                                                                                originalDownloadRequest,
                                                                                getObjectRequest,
                                                                                headObjectResponse);
        newDownloadFileRequest = attachIfMatch(newDownloadFileRequest, resumableFileDownload);
        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
            rangeResumeTransformer(newDownloadFileRequest, resumableFileDownload.bytesTransferred());
        return Pair.of(newDownloadFileRequest, responseTransformer);
    }

    /**
     * Returns a transformer that writes the resumed bytes starting at file offset {@code bytesTransferred}. The destination
     * file holds the requested range from offset 0, so this is where the first byte of the resumed range belongs.
     */
    private static AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> rangeResumeTransformer(
        DownloadFileRequest newDownloadFileRequest,
        long bytesTransferred) {
        if (bytesTransferred == 0) {
            // WRITE_TO_POSITION does not create the file, and with nothing transferred it may not exist.
            return fileAsyncResponseTransformer(newDownloadFileRequest);
        }
        return AsyncResponseTransformer.toFile(newDownloadFileRequest.destination(),
                                               FileTransformerConfiguration.builder()
                                                                           .fileWriteOption(WRITE_TO_POSITION)
                                                                           .position(bytesTransferred)
                                                                           .failureBehavior(LEAVE)
                                                                           .build());
    }

    /**
     * Determines whether the S3 object or the local file was modified while the download was paused, in which case the
     * download has to be restarted from the beginning. Logs the reason at debug level.
     *
     * @return true if the whole object must be downloaded again, false if the remaining bytes can be fetched
     */
    private static boolean isObjectOrFileModified(ResumableFileDownload resumableFileDownload,
                                                  HeadObjectResponse headObjectResponse) {
        DownloadFileRequest downloadRequest = resumableFileDownload.downloadFileRequest();
        Instant lastModified = resumableFileDownload.s3ObjectLastModified().orElse(null);
        String resumableFileDownloadEtag = resumableFileDownload.s3ObjectEtag().orElse(null);

        String s3ObjectEtag = headObjectResponse.eTag();
        boolean etagModified = resumableFileDownloadEtag != null &&
                               !resumableFileDownloadEtag.equals(s3ObjectEtag);

        boolean s3ObjectModified = !headObjectResponse.lastModified().equals(lastModified);
        boolean fileModified = !fileNotModified(resumableFileDownload.bytesTransferred(),
                                                resumableFileDownload.fileLastModified(),
                                                downloadRequest.destination());

        if (fileModified || s3ObjectModified || etagModified) {
            logIfNeeded(downloadRequest, downloadRequest.getObjectRequest(), fileModified, s3ObjectModified, etagModified);
            return true;
        }
        return false;
    }

    /**
     * Builds the {@link DownloadFileRequest} for resuming a paused download that is being written to the destination file by
     * CRT rather than by an {@link AsyncResponseTransformer}. Unlike
     * {@link #toDownloadFileRequestAndTransformer(ResumableFileDownload, HeadObjectResponse, DownloadFileRequest, ResumeAction)}
     * there is no transformer to pair the request with, and no part-GET variant to consider, since the CRT-based client always
     * downloads an object with a single meta request. When resuming with a range GET, the request's {@code If-Match} is set to
     * the ETag of the paused download; a restart from the beginning does not add one.
     *
     * @param resumeAction the action returned by {@link #resumeAction}, either {@link ResumeAction#CONTINUE_RANGE} or
     *     {@link ResumeAction#RESTART}
     */
    public static DownloadFileRequest toCrtDownloadFileRequest(ResumableFileDownload resumableFileDownload,
                                                              HeadObjectResponse headObjectResponse,
                                                              DownloadFileRequest originalDownloadRequest,
                                                              ResumeAction resumeAction) {
        GetObjectRequest getObjectRequest = originalDownloadRequest.getObjectRequest();
        switch (resumeAction) {
            case CONTINUE_RANGE:
                log.debug(() -> "Resuming the paused download with a range GET for the remaining bytes.");
                DownloadFileRequest resumed = resumedDownloadFileRequest(resumableFileDownload, originalDownloadRequest,
                                                                          getObjectRequest, headObjectResponse);
                return attachIfMatch(resumed, resumableFileDownload);
            case RESTART:
                return newDownloadFileRequest(originalDownloadRequest, getObjectRequest, headObjectResponse);
            default:
                throw new IllegalArgumentException("Unexpected resume action: " + resumeAction);
        }
    }

    /**
     * Pins the resumed request to the ETag of the object that was being downloaded before the pause, so S3 rejects the request
     * with 412 rather than serving bytes of a replacement object. Any If-Match on the original request is replaced: the token
     * ETag came from a response that already satisfied it. If the token has no ETag, the request is returned unchanged.
     */
    private static DownloadFileRequest attachIfMatch(DownloadFileRequest downloadRequest,
                                                     ResumableFileDownload resumableFileDownload) {
        String s3ObjectEtag = resumableFileDownload.s3ObjectEtag().orElse(null);
        if (s3ObjectEtag == null) {
            return downloadRequest;
        }
        GetObjectRequest getObjectRequest = downloadRequest.getObjectRequest();
        return downloadRequest.toBuilder()
                              .getObjectRequest(getObjectRequest.toBuilder().ifMatch(s3ObjectEtag).build())
                              .build();
    }

    private static AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> fileAsyncResponseTransformer(
        DownloadFileRequest newDownloadFileRequest) {
        return AsyncResponseTransformer.toFile(newDownloadFileRequest.destination(),
                                               FileTransformerConfiguration.defaultCreateOrReplaceExisting());
    }

    private static void logIfNeeded(DownloadFileRequest downloadRequest,
                                    GetObjectRequest getObjectRequest,
                                    boolean fileModified,
                                    boolean s3ObjectModified,
                                    boolean s3ObjectEtagModified) {
        if (log.logger().isDebugEnabled()) {
            if (s3ObjectModified) {
                log.debug(() -> LogSanitizer.escapeControlCharacters(
                    String.format("The requested object in bucket (%s) with key (%s) "
                                  + "has been modified on Amazon S3 since the last "
                                  + "pause. The SDK will download the S3 object from "
                                  + "the beginning",
                                  getObjectRequest.bucket(), getObjectRequest.key())));
            }

            if (fileModified) {
                log.debug(() -> LogSanitizer.escapeControlCharacters(
                    String.format("The file (%s) has been modified since "
                                  + "the last pause. " +
                                  "The SDK will download the requested object in bucket"
                                  + " (%s) with key (%s) from "
                                  + "the "
                                  + "beginning.",
                                  downloadRequest.destination(),
                                  getObjectRequest.bucket(),
                                  getObjectRequest.key())));
            }
            if (s3ObjectEtagModified) {
                log.debug(() -> LogSanitizer.escapeControlCharacters(
                    String.format("The ETag of the requested object in bucket (%s) with key (%s) "
                                  + "has changed since the last "
                                  + "pause. The SDK will download the S3 object from "
                                  + "the beginning",
                                  getObjectRequest.bucket(), getObjectRequest.key())));
            }

        }
    }

    private static DownloadFileRequest resumedDownloadFileRequest(ResumableFileDownload resumableFileDownload,
                                                                  DownloadFileRequest downloadRequest,
                                                                  GetObjectRequest getObjectRequest,
                                                                  HeadObjectResponse headObjectResponse) {
        String resumedRange = resumedRange(getObjectRequest.range(), resumableFileDownload.bytesTransferred(),
                                           headObjectResponse.contentLength());

        GetObjectRequest newGetObjectRequest =
            getObjectRequest.toBuilder()
                            .ifUnmodifiedSince(ifUnmodifiedSince(getObjectRequest, headObjectResponse))
                            .range(resumedRange)
                            .build();

        return downloadRequest.toBuilder()
                              .getObjectRequest(newGetObjectRequest)
                              .build();
    }

    /**
     * Returns the earlier of the caller's If-Unmodified-Since and the object's last-modified time, so the resumed GET fails if
     * the object changes after the HeadObject request and still meets the caller's condition.
     */
    private static Instant ifUnmodifiedSince(GetObjectRequest getObjectRequest, HeadObjectResponse headObjectResponse) {
        Instant callerIfUnmodifiedSince = getObjectRequest.ifUnmodifiedSince();
        Instant lastModified = headObjectResponse.lastModified();
        if (callerIfUnmodifiedSince == null) {
            return lastModified;
        }
        if (lastModified == null || callerIfUnmodifiedSince.isBefore(lastModified)) {
            return callerIfUnmodifiedSince;
        }
        return lastModified;
    }

    /**
     * Computes the Range header for the bytes of a paused download that are not yet in the destination file. The original
     * range must be one that {@link #fileLength} can parse.
     */
    private static String resumedRange(String originalRange, long bytesTransferred, long objectSize) {
        if (originalRange == null) {
            return "bytes=" + bytesTransferred + "-" + objectSize;
        }
        long[] parsedRange = parseRange(originalRange, objectSize);
        return "bytes=" + (parsedRange[0] + bytesTransferred) + "-" + Math.min(parsedRange[1], objectSize - 1);
    }

    /**
     * Returns the length of the destination file once the download completes: the length of {@code range} clipped to an
     * object of {@code objectSize} bytes, or {@code objectSize} without a range. Returns null if the range cannot be parsed or
     * holds no byte of the object.
     */
    private static Long fileLength(String range, long objectSize) {
        if (range == null) {
            return objectSize;
        }
        long[] parsedRange = parseRange(range, objectSize);
        if (parsedRange == null) {
            return null;
        }
        long end = Math.min(parsedRange[1], objectSize - 1);
        return end < parsedRange[0] ? null : end - parsedRange[0] + 1;
    }

    /**
     * Parses a "bytes=start-end", "bytes=start-", or "bytes=-suffix" range header into [start, end].
     * Open-ended ranges use contentLength - 1 as the end.
     * Suffix ranges are resolved to absolute offsets using contentLength.
     * Returns null for multi-range values or malformed input.
     */
    private static long[] parseRange(String range, long contentLength) {
        if (range == null || !range.startsWith("bytes=")) {
            return null;
        }
        String rangeValue = range.substring("bytes=".length());
        int dashIndex = rangeValue.indexOf('-');
        if (dashIndex < 0) {
            return null;
        }
        if (dashIndex == 0) {
            try {
                long suffixLength = Long.parseLong(rangeValue.substring(1));
                if (suffixLength <= 0) {
                    return null;
                }
                long start = contentLength - suffixLength;
                return new long[]{Math.max(0, start), contentLength - 1};
            } catch (NumberFormatException e) {
                return null;
            }
        }
        try {
            long start = Long.parseLong(rangeValue.substring(0, dashIndex));
            String endPart = rangeValue.substring(dashIndex + 1);
            long end = endPart.isEmpty() ? contentLength - 1 : Long.parseLong(endPart);
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Builds the request for downloading the object from the beginning. It gets a new {@link MultipartDownloadResumeContext},
     * otherwise the multipart client would skip the parts the paused download had completed.
     */
    private static DownloadFileRequest newDownloadFileRequest(DownloadFileRequest originalDownloadRequest,
                                                              GetObjectRequest getObjectRequest,
                                                              HeadObjectResponse headObjectResponse) {
        GetObjectRequest newGetObjectRequest =
            withResumeContext(getObjectRequest, new MultipartDownloadResumeContext())
                .toBuilder()
                .ifUnmodifiedSince(ifUnmodifiedSince(getObjectRequest, headObjectResponse))
                .build();
        return originalDownloadRequest.toBuilder()
                                      .getObjectRequest(newGetObjectRequest)
                                      .build();
    }

    /**
     * Returns {@code downloadRequest} with a copy of its {@link MultipartDownloadResumeContext}, or {@code downloadRequest}
     * itself if it has none. A download records the parts it completes in its resume context, so a copy does not change while
     * the download that uses the original is still running.
     */
    public static DownloadFileRequest withResumeContextCopy(DownloadFileRequest downloadRequest) {
        GetObjectRequest getObjectRequest = downloadRequest.getObjectRequest();
        return MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest)
                                     .map(ctx -> downloadRequest.copy(
                                         r -> r.getObjectRequest(withResumeContext(getObjectRequest, copyOf(ctx)))))
                                     .orElse(downloadRequest);
    }

    private static MultipartDownloadResumeContext copyOf(MultipartDownloadResumeContext resumeContext) {
        MultipartDownloadResumeContext copy = new MultipartDownloadResumeContext(resumeContext.completedParts(),
                                                                                 resumeContext.bytesToLastCompletedParts());
        Integer totalParts = resumeContext.totalParts();
        if (totalParts != null) {
            copy.totalParts(totalParts);
        }
        copy.response(resumeContext.response());
        return copy;
    }

    private static GetObjectRequest withResumeContext(GetObjectRequest getObjectRequest,
                                                      MultipartDownloadResumeContext resumeContext) {
        AwsRequestOverrideConfiguration overrideConfiguration =
            getObjectRequest.overrideConfiguration()
                            .map(AwsRequestOverrideConfiguration::toBuilder)
                            .orElseGet(AwsRequestOverrideConfiguration::builder)
                            .putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, resumeContext)
                            .build();
        return getObjectRequest.toBuilder().overrideConfiguration(overrideConfiguration).build();
    }

    /**
     * Returns the response of a resumed download whose destination file already holds every requested byte: the HeadObject
     * response, with the Content-Length and, for a range, the Content-Range of the bytes in the file.
     */
    public static GetObjectResponse completedDownloadResponse(ResumableFileDownload resumableFileDownload,
                                                              HeadObjectResponse headObjectResponse) {
        GetObjectResponse.Builder builder = GetObjectResponse.builder();
        Map<String, SdkField<?>> getObjectFields = builder.sdkFields().stream()
                                                          .collect(Collectors.toMap(SdkField::memberName, Function.identity()));
        for (SdkField<?> headObjectField : headObjectResponse.sdkFields()) {
            SdkField<?> getObjectField = getObjectFields.get(headObjectField.memberName());
            if (getObjectField != null && getObjectField.marshallingType() == headObjectField.marshallingType()) {
                getObjectField.set(builder, headObjectField.getValueOrDefault(headObjectResponse));
            }
        }

        long fileLength = resumableFileDownload.bytesTransferred();
        builder.contentLength(fileLength);
        String range = resumableFileDownload.downloadFileRequest().getObjectRequest().range();
        if (range != null) {
            long objectSize = headObjectResponse.contentLength();
            long start = parseRange(range, objectSize)[0];
            builder.contentRange("bytes " + start + "-" + (start + fileLength - 1) + "/" + objectSize);
        }
        if (headObjectResponse.responseMetadata() != null) {
            builder.responseMetadata(headObjectResponse.responseMetadata());
        }
        builder.sdkHttpResponse(headObjectResponse.sdkHttpResponse());
        return builder.build();
    }

    /**
     * Returns the length of the destination file once the download completes, using the object size from {@code response},
     * the response to a GET of the download. Returns null if the length is unknown or zero, which a
     * {@link ResumableFileDownload} does not accept as its total size.
     */
    public static Long totalSizeInBytes(GetObjectRequest getObjectRequest, GetObjectResponse response) {
        if (getObjectRequest.partNumber() != null) {
            return positiveOrNull(response.contentLength());
        }
        OptionalLong objectSize = ContentRangeParser.totalBytes(response.contentRange());
        if (objectSize.isPresent()) {
            return totalSizeInBytes(getObjectRequest, objectSize.getAsLong());
        }
        // Without a Content-Range, the response holds the whole object.
        return totalSizeInBytes(getObjectRequest, response.contentLength());
    }

    /**
     * Returns the length of the destination file once the download of an object of {@code objectSize} bytes completes.
     * Returns null if the length is unknown or zero, which a {@link ResumableFileDownload} does not accept as its total size.
     */
    public static Long totalSizeInBytes(GetObjectRequest getObjectRequest, Long objectSize) {
        return objectSize == null ? null : positiveOrNull(fileLength(getObjectRequest.range(), objectSize));
    }

    private static Long positiveOrNull(Long value) {
        return value == null || value <= 0 ? null : value;
    }
}
