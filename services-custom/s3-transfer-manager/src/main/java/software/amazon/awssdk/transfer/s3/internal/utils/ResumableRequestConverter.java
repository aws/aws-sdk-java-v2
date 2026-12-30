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

import java.util.Optional;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.FileTransformerConfiguration;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadUtils;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.utils.LogSanitizer;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.Pair;

@SdkInternalApi
public final class ResumableRequestConverter {
    private static final Logger log = Logger.loggerFor(S3TransferManager.class);

    private ResumableRequestConverter() {
    }

    /**
     * Converts a {@link ResumableFileDownload} to {@link DownloadFileRequest} and {@link AsyncResponseTransformer} pair.
     * <p>
     * If before resuming the download the file on disk was modified, or the s3 object was modified, we need to restart the
     * download from the beginning. The same applies if individual parts had completed but the multipart download state that
     * records them is not available, for example because the {@link ResumableFileDownload} was serialized.
     * <p>
     * If the original requests has some individual parts downloaded, we need to make a multipart GET for the remaining parts.
     * <p>
     * Else, we need to make a ranged GET for the remaining bytes.
     */
    public static Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>>
        toDownloadFileRequestAndTransformer(ResumableFileDownload resumableFileDownload,
                                        HeadObjectResponse headObjectResponse,
                                        DownloadFileRequest originalDownloadRequest) {

        GetObjectRequest getObjectRequest = originalDownloadRequest.getObjectRequest();
        DownloadFileRequest newDownloadFileRequest;

        if (shouldRestartDownload(resumableFileDownload, headObjectResponse, getObjectRequest)) {
            newDownloadFileRequest = newDownloadFileRequest(originalDownloadRequest, getObjectRequest, headObjectResponse);

            AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
                fileAsyncResponseTransformer(newDownloadFileRequest);
            return Pair.of(newDownloadFileRequest, responseTransformer);
        }

        if (hasRemainingParts(getObjectRequest)) {
            log.debug(() -> "The paused download was performed with part GET, now resuming download of remaining parts");
            AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
                AsyncResponseTransformer.toFile(originalDownloadRequest.destination(),
                                                FileTransformerConfiguration.builder()
                                                                            .fileWriteOption(WRITE_TO_POSITION)
                                                                            .position(0L)
                                                                            .failureBehavior(LEAVE)
                                                                            .build());
            return Pair.of(attachIfMatch(originalDownloadRequest, resumableFileDownload), responseTransformer);
        }

        return resumeWithRangeGetIfPossible(resumableFileDownload, headObjectResponse, originalDownloadRequest);
    }

    /**
     * Resumes the paused download by fetching the remaining bytes with one range GET. The range starts
     * {@code bytesTransferred} bytes past the start of the original range (or of the object, without one), and its bytes are
     * written to the destination file at offset {@code bytesTransferred}. That is only correct when the paused download wrote
     * the file in order: a single GET (a non-multipart client, or a user range), or a multipart download paused before its
     * first part completed. Tokens with completed parts are handled before this is called. If a user-specified range cannot
     * be parsed or no requested byte remains, the download restarts from the beginning instead.
     */
    private static Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>>
        resumeWithRangeGetIfPossible(ResumableFileDownload resumableFileDownload,
                           HeadObjectResponse headObjectResponse,
                           DownloadFileRequest originalDownloadRequest) {
        GetObjectRequest getObjectRequest = originalDownloadRequest.getObjectRequest();
        log.debug(() -> "The paused download was performed with range GET, now resuming download of remaining bytes.");
        DownloadFileRequest newDownloadFileRequest = resumedDownloadFileRequest(resumableFileDownload,
                                                                                originalDownloadRequest,
                                                                                getObjectRequest,
                                                                                headObjectResponse);
        if (newDownloadFileRequest == null) {
            log.debug(() -> LogSanitizer.escapeControlCharacters(
                "Could not compute a range for the remaining bytes [originalRange="
                + Optional.ofNullable(getObjectRequest.range()).orElse("none")
                + ", bytesTransferred=" + resumableFileDownload.bytesTransferred()
                + "]. The SDK will re-download the object from the beginning."));
            newDownloadFileRequest = newDownloadFileRequest(originalDownloadRequest, getObjectRequest, headObjectResponse);
            AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
                fileAsyncResponseTransformer(newDownloadFileRequest);
            return Pair.of(newDownloadFileRequest, responseTransformer);
        }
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
     * Determines whether a paused download has to be restarted from the beginning rather than continued from where it left
     * off.
     */
    private static boolean shouldRestartDownload(ResumableFileDownload resumableFileDownload,
                                                 HeadObjectResponse headObjectResponse,
                                                 GetObjectRequest getObjectRequest) {
        // partNumber and Range cannot coexist, S3 rejects with 400 InvalidRequest, so a part download is restarted with
        // CREATE_OR_REPLACE.
        return getObjectRequest.partNumber() != null
               || isObjectOrFileModified(resumableFileDownload, headObjectResponse)
               || completedPartsMissingFromResumeContext(resumableFileDownload, getObjectRequest);
    }

    /** Returns {@code true} only if the destination file is complete. */
    public static boolean isDownloadComplete(ResumableFileDownload resumableFileDownload,
                                             HeadObjectResponse headObjectResponse) {
        GetObjectRequest getObjectRequest = resumableFileDownload.downloadFileRequest().getObjectRequest();
        String range = Optional.ofNullable(getObjectRequest.range()).orElse("bytes=0-");
        long[] requestedRange = parseRange(range, headObjectResponse.contentLength());
        long bytesTransferred = resumableFileDownload.bytesTransferred();
        return requestedRange != null
               && bytesTransferred > 0
               && bytesTransferred == requestedRange[1] - requestedRange[0] + 1
               && getObjectRequest.partNumber() == null
               && resumableFileDownload.completedParts().isEmpty()
               && !isFileModified(resumableFileDownload)
               && !isS3ObjectModified(resumableFileDownload, headObjectResponse)
               && !isEtagModified(resumableFileDownload, headObjectResponse);
    }

    /**
     * Returns {@code true} unless the token shows that bytes are missing from the destination file. The total size in the token
     * can be the size of the object or of the last response.
     */
    public static boolean canBeComplete(ResumableFileDownload resumableFileDownload) {
        long bytesTransferred = resumableFileDownload.bytesTransferred();
        long totalSize = resumableFileDownload.totalSizeInBytes().orElse(0);
        if (bytesTransferred >= totalSize) {
            return true;
        }
        long[] requestedRange = parseRange(resumableFileDownload.downloadFileRequest().getObjectRequest().range(), totalSize);
        return requestedRange != null
               && requestedRange[0] <= requestedRange[1]
               && bytesTransferred >= requestedRange[1] - requestedRange[0] + 1;
    }

    /** Returns the response for a resumed download that had already finished. */
    public static GetObjectResponse completedDownloadResponse(ResumableFileDownload resumableFileDownload,
                                                              HeadObjectResponse headObjectResponse) {
        // No GetObject was sent, so the object's details come from HeadObject.
        GetObjectResponse fullObjectResponse = toGetObjectResponse(headObjectResponse);
        String range = resumableFileDownload.downloadFileRequest().getObjectRequest().range();
        if (range == null) {
            return fullObjectResponse;
        }
        long objectSize = headObjectResponse.contentLength();
        long[] requestedRange = parseRange(range, objectSize);
        String contentRange = "bytes " + requestedRange[0] + "-" + requestedRange[1] + "/" + objectSize;
        return fullObjectResponse.copy(r -> r.contentLength(resumableFileDownload.bytesTransferred())
                                             .contentRange(contentRange));
    }

    private static GetObjectResponse toGetObjectResponse(HeadObjectResponse headObjectResponse) {
        GetObjectResponse.Builder builder = GetObjectResponse.builder();
        builder.sdkFields().forEach(field -> headObjectResponse.getValueForField(field.memberName(), Object.class)
                                                               .ifPresent(value -> field.set(builder, value)));
        builder.responseMetadata(headObjectResponse.responseMetadata());
        builder.sdkHttpResponse(headObjectResponse.sdkHttpResponse());
        return builder.build();
    }

    /**
     * Determines whether the S3 object or the local file was modified while the download was paused, in which case the
     * download has to be restarted from the beginning. Logs the reason at debug level.
     *
     * @return true if the whole object must be downloaded again, false if the remaining bytes can be fetched
     */
    public static boolean isObjectOrFileModified(ResumableFileDownload resumableFileDownload,
                                                 HeadObjectResponse headObjectResponse) {
        boolean fileModified = isFileModified(resumableFileDownload);
        boolean s3ObjectModified = isS3ObjectModified(resumableFileDownload, headObjectResponse);
        boolean etagModified = isEtagModified(resumableFileDownload, headObjectResponse);
        if (fileModified || s3ObjectModified || etagModified) {
            DownloadFileRequest downloadRequest = resumableFileDownload.downloadFileRequest();
            logIfNeeded(downloadRequest, downloadRequest.getObjectRequest(), fileModified, s3ObjectModified, etagModified);
            return true;
        }
        return false;
    }

    private static boolean isFileModified(ResumableFileDownload resumableFileDownload) {
        return !fileNotModified(resumableFileDownload.bytesTransferred(),
                                resumableFileDownload.fileLastModified(),
                                resumableFileDownload.downloadFileRequest().destination());
    }

    private static boolean isS3ObjectModified(ResumableFileDownload resumableFileDownload,
                                              HeadObjectResponse headObjectResponse) {
        return !headObjectResponse.lastModified().equals(resumableFileDownload.s3ObjectLastModified().orElse(null));
    }

    private static boolean isEtagModified(ResumableFileDownload resumableFileDownload, HeadObjectResponse headObjectResponse) {
        return resumableFileDownload.s3ObjectEtag()
                                    .map(etag -> !etag.equals(headObjectResponse.eTag()))
                                    .orElse(false);
    }

    /**
     * Builds the {@link DownloadFileRequest} for resuming a paused download that is being written to the destination file by
     * CRT rather than by an {@link AsyncResponseTransformer}. Unlike
     * {@link #toDownloadFileRequestAndTransformer(ResumableFileDownload, HeadObjectResponse, DownloadFileRequest)} there is no
     * transformer to pair the request with, and no part-GET variant to consider, since the CRT-based client always downloads
     * an object with a single meta request. When resuming with a range GET, the request's {@code If-Match} is set to the ETag
     * of the paused download; a restart from the beginning does not add one.
     *
     * @param restartFromBeginning whether the whole object should be downloaded again rather than only the remaining bytes
     */
    public static DownloadFileRequest toCrtDownloadFileRequest(ResumableFileDownload resumableFileDownload,
                                                              HeadObjectResponse headObjectResponse,
                                                              DownloadFileRequest originalDownloadRequest,
                                                              boolean restartFromBeginning) {
        GetObjectRequest getObjectRequest = originalDownloadRequest.getObjectRequest();
        if (restartFromBeginning) {
            return newDownloadFileRequest(originalDownloadRequest, getObjectRequest, headObjectResponse);
        }

        log.debug(() -> "Resuming the paused download with a range GET for the remaining bytes.");
        DownloadFileRequest resumed = resumedDownloadFileRequest(resumableFileDownload, originalDownloadRequest,
                                                                  getObjectRequest, headObjectResponse);
        if (resumed == null) {
            log.debug(() -> LogSanitizer.escapeControlCharacters(
                "Could not compute resumed range for the original range '"
                + getObjectRequest.range()
                + "'. The SDK will re-download the object from the beginning."));
            return newDownloadFileRequest(originalDownloadRequest, getObjectRequest, headObjectResponse);
        }
        return attachIfMatch(resumed, resumableFileDownload);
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

    /**
     * Returns true if the {@link ResumableFileDownload} lists completed parts but the {@link MultipartDownloadResumeContext}
     * on its request does not record them, for example because the token was serialized. The paused download fetched parts
     * that are written at their own offsets, so the file may have gaps, and the download restarts from the beginning.
     */
    private static boolean completedPartsMissingFromResumeContext(ResumableFileDownload resumableFileDownload,
                                                                  GetObjectRequest getObjectRequest) {
        boolean tokenHasCompletedParts = !resumableFileDownload.completedParts().isEmpty();
        boolean resumeContextHasCompletedParts =
            MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest)
                                  .map(ctx -> !ctx.completedParts().isEmpty())
                                  .orElse(false);
        if (!tokenHasCompletedParts || resumeContextHasCompletedParts) {
            return false;
        }
        log.debug(() -> "The paused download had completed individual parts, but the resume context that records them is "
                        + "not available, for example because the ResumableFileDownload was serialized. The SDK will download "
                        + "the S3 object from the beginning.");
        return true;
    }

    private static boolean hasRemainingParts(GetObjectRequest getObjectRequest) {
        Optional<MultipartDownloadResumeContext> optCtx = MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest);
        if (!optCtx.isPresent()) {
            return false;
        }
        MultipartDownloadResumeContext ctx = optCtx.get();
        if (ctx.response() != null && ctx.response().partsCount() == null) {
            return false;
        }
        return !ctx.completedParts().isEmpty();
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
        long bytesTransferred = resumableFileDownload.bytesTransferred();
        String resumedRange = computeResumedRange(getObjectRequest.range(), bytesTransferred,
                                                  headObjectResponse.contentLength());

        if (resumedRange == null) {
            return null;
        }

        GetObjectRequest newGetObjectRequest =
            getObjectRequest.toBuilder()
                            .ifUnmodifiedSince(headObjectResponse.lastModified())
                            .range(resumedRange)
                            .build();

        return downloadRequest.toBuilder()
                              .getObjectRequest(newGetObjectRequest)
                              .build();
    }

    /**
     * Returns {@code true} if the original range cannot be parsed or no requested byte remains.
     */
    public static boolean hasUnresumableRange(DownloadFileRequest downloadRequest, long bytesTransferred,
                                              long contentLength) {
        return computeResumedRange(downloadRequest.getObjectRequest().range(), bytesTransferred, contentLength) == null;
    }

    /**
     * Computes the Range header for a resumed download. Returns {@code null} if the original range
     * cannot be parsed or no requested byte remains.
     */
    private static String computeResumedRange(String originalRange, long bytesTransferred, long contentLength) {
        if (originalRange != null) {
            long[] parsedRange = parseRange(originalRange, contentLength);
            if (parsedRange != null) {
                long originalStart = parsedRange[0];
                long originalEnd = parsedRange[1];
                long resumedStart = originalStart + bytesTransferred;
                if (resumedStart > originalEnd) {
                    return null;
                }
                return "bytes=" + resumedStart + "-" + originalEnd;
            }
            // Range was present but could not be parsed (multi-range or malformed).
            // We cannot safely compute the resumed offset, so signal the caller to restart from the beginning.
            return null;
        }
        if (bytesTransferred >= contentLength) {
            return null;
        }
        return "bytes=" + bytesTransferred + "-" + contentLength;
    }

    /**
     * Parses a "bytes=start-end", "bytes=start-", or "bytes=-suffix" range header into [start, end].
     * Open-ended ranges and ranges that end past the object use contentLength - 1 as the end.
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
            long end = endPart.isEmpty() ? contentLength - 1 : Math.min(Long.parseLong(endPart), contentLength - 1);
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
        AwsRequestOverrideConfiguration overrideConfiguration =
            getObjectRequest.overrideConfiguration()
                            .map(AwsRequestOverrideConfiguration::toBuilder)
                            .orElseGet(AwsRequestOverrideConfiguration::builder)
                            .putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, new MultipartDownloadResumeContext())
                            .build();
        return originalDownloadRequest.toBuilder()
                                      .getObjectRequest(
                                          getObjectRequest.toBuilder()
                                                          .ifUnmodifiedSince(headObjectResponse.lastModified())
                                                          .overrideConfiguration(overrideConfiguration)
                                                          .build())
                                      .build();
    }
}
