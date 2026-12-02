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

package software.amazon.awssdk.s3.mockserver.testarchive.helpers;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.regions.providers.DefaultAwsRegionProviderChain;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortIncompleteMultipartUpload;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.BucketNamespace;
import software.amazon.awssdk.services.s3.model.BucketType;
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DataRedundancy;
import software.amazon.awssdk.services.s3.model.EncryptionType;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.GetBucketEncryptionResponse;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningResponse;
import software.amazon.awssdk.services.s3.model.LifecycleExpiration;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.LifecycleRuleFilter;
import software.amazon.awssdk.services.s3.model.LocationType;
import software.amazon.awssdk.services.s3.model.NoncurrentVersionExpiration;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionConfiguration;
import software.amazon.awssdk.services.s3.model.ServerSideEncryptionRule;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.utils.SystemSetting;

public final class AccountRegionalBucket {

    public static final String KEY_PREFIX_VARIABLE = "MOCKSERVER_KEY_PREFIX";
    public static final String KEY_PREFIX_PROPERTY = "mockserver.keyPrefix";

    static final int MAX_KEY_PREFIX_LENGTH = 64;

    private static final Logger LOG = LogManager.getLogger(AccountRegionalBucket.class);

    private static final Pattern KEY_PREFIX = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/");

    private static final SystemSetting KEY_PREFIX_SETTING = new SystemSetting() {
        @Override
        public String property() {
            return KEY_PREFIX_PROPERTY;
        }

        @Override
        public String environmentVariable() {
            return KEY_PREFIX_VARIABLE;
        }

        @Override
        public String defaultValue() {
            return null;
        }
    };

    private static final String NAMESPACE_SUFFIX = "-an";
    private static final String DIRECTORY_SUFFIX = "--x-s3";
    private static final String MOCK_ACCOUNT_ID = "000000000000";
    private static final int MAX_NAME_LENGTH = 63;

    private static final int EXPIRE_OBJECTS_AFTER_DAYS = 7;
    private static final int ABORT_INCOMPLETE_MPU_AFTER_DAYS = 1;
    private static final int EXPIRE_NONCURRENT_VERSIONS_AFTER_DAYS = 1;

    private static final Region FALLBACK_REGION = Region.US_WEST_2;

    private static final Map<Region, String> EXPRESS_ZONE_IDS = expressZoneIds();

    public enum Flavor {
        PLAIN("mockserver-sdk-testing", false, false),
        VERSIONED("mockserver-sdk-versioned", true, false),
        EXPRESS("mockserver-sdk-express", false, true);

        private final String prefix;
        private final boolean versioned;
        private final boolean directory;

        Flavor(String prefix, boolean versioned, boolean directory) {
            this.prefix = prefix;
            this.versioned = versioned;
            this.directory = directory;
        }

        public String prefix() {
            return prefix;
        }

        public boolean versioned() {
            return versioned;
        }

        public boolean directory() {
            return directory;
        }
    }

    public static final AccountRegionalBucket MOCK =
            new AccountRegionalBucket(Flavor.PLAIN, FALLBACK_REGION, MOCK_ACCOUNT_ID);

    public static final AccountRegionalBucket MOCK_VERSIONED =
            new AccountRegionalBucket(Flavor.VERSIONED, FALLBACK_REGION, MOCK_ACCOUNT_ID);

    public static final AccountRegionalBucket MOCK_EXPRESS =
            new AccountRegionalBucket(Flavor.EXPRESS, FALLBACK_REGION, MOCK_ACCOUNT_ID);

    private static final Object LOCK = new Object();
    private static final Map<Flavor, AccountRegionalBucket> RESOLVED = new EnumMap<>(Flavor.class);
    private static final Map<Flavor, IllegalStateException> FAILURE = new EnumMap<>(Flavor.class);
    private static volatile AwsCredentialsProvider CREDENTIALS;

    private final Flavor flavor;
    private final Region region;
    private final String accountId;
    private final String name;
    private final String keyPrefix;

    private AccountRegionalBucket(final Flavor flavor, final Region region,
                                  final String accountId) {
        this(flavor, region, accountId, "");
    }

    private AccountRegionalBucket(final Flavor flavor, final Region region,
                                  final String accountId, final String keyPrefix) {
        this.flavor = flavor;
        this.region = region;
        this.accountId = accountId;
        this.name = nameFor(flavor, region, accountId);
        this.keyPrefix = keyPrefix;
    }

    public Flavor flavor() {
        return flavor;
    }

    public Region region() {
        return region;
    }

    public String accountId() {
        return accountId;
    }

    public String name() {
        return name;
    }

    public Optional<String> zoneId() {
        return flavor.directory() ? zoneIdFor(region) : Optional.empty();
    }

    public String objectKey(final String key) {
        return keyPrefix + key;
    }

    AccountRegionalBucket withKeyPrefix(final String keyPrefix) {
        return new AccountRegionalBucket(flavor, region, accountId, keyPrefixFrom(keyPrefix));
    }

    public String keyPrefix() {
        return keyPrefix;
    }

    static String keyPrefixFrom(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if (raw.length() > MAX_KEY_PREFIX_LENGTH || !KEY_PREFIX.matcher(raw).matches()) {
            throw new IllegalStateException(KEY_PREFIX_VARIABLE + " (or the system property " + KEY_PREFIX_PROPERTY
                    + ", which wins over it) is set to an unusable object-key prefix: \""
                    + printable(raw) + "\" (" + raw.length() + " characters). It must be empty, or one key segment"
                    + " ending in '/' of at most " + MAX_KEY_PREFIX_LENGTH + " characters: a letter or digit, then"
                    + " letters, digits, '.', '_' or '-', then '/' (for example HydraTest-ITL-2/). Unset both to run"
                    + " with no prefix.");
        }
        return raw;
    }

    private static String printable(final String raw) {
        StringBuilder shown = new StringBuilder();
        for (char c : raw.toCharArray()) {
            if (c >= ' ' && c <= '~') {
                shown.append(c);
            } else {
                shown.append(String.format("\\u%04x", (int) c));
            }
        }
        return shown.toString();
    }

    public boolean versioned() {
        return flavor.versioned();
    }

    static String nameFor(final Flavor flavor, final Region region, final String accountId) {
        String name;
        if (flavor.directory()) {
            String zoneId = zoneIdFor(region).orElseThrow(() -> new IllegalStateException(
                    "No S3 Express One Zone Availability Zone is configured for region " + region.id()
                            + ", so the directory bucket cannot be named there. Run in one of "
                            + EXPRESS_ZONE_IDS.keySet() + " (set AWS_REGION), or add the region's zone id"
                            + " to AccountRegionalBucket.EXPRESS_ZONE_IDS."));
            name = flavor.prefix() + "-" + accountId + "--" + zoneId + DIRECTORY_SUFFIX;
        } else {
            name = flavor.prefix() + "-" + accountId + "-" + region.id() + NAMESPACE_SUFFIX;
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalStateException("Derived bucket name is " + name.length()
                    + " characters, over S3's limit of " + MAX_NAME_LENGTH + ": " + name
                    + " — shorten " + flavor + "'s prefix in AccountRegionalBucket.Flavor.");
        }
        return name;
    }

    static Optional<String> zoneIdFor(final Region region) {
        return Optional.ofNullable(EXPRESS_ZONE_IDS.get(region));
    }

    static Set<Region> expressRegions() {
        return EXPRESS_ZONE_IDS.keySet();
    }

    private static Map<Region, String> expressZoneIds() {
        Map<Region, String> zones = new LinkedHashMap<>();
        zones.put(Region.US_EAST_1, "use1-az4");
        zones.put(Region.US_EAST_2, "use2-az1");
        zones.put(Region.US_WEST_1, "usw1-az1");
        zones.put(Region.US_WEST_2, "usw2-az1");
        zones.put(Region.AP_EAST_1, "ape1-az1");
        zones.put(Region.AP_SOUTHEAST_3, "apse3-az1");
        zones.put(Region.AP_SOUTH_1, "aps1-az1");
        zones.put(Region.AP_NORTHEAST_2, "apne2-az3");
        zones.put(Region.AP_SOUTHEAST_1, "apse1-az1");
        zones.put(Region.AP_SOUTHEAST_2, "apse2-az1");
        zones.put(Region.AP_NORTHEAST_1, "apne1-az1");
        zones.put(Region.EU_CENTRAL_1, "euc1-az1");
        zones.put(Region.EU_WEST_1, "euw1-az1");
        zones.put(Region.EU_WEST_2, "euw2-az1");
        zones.put(Region.EU_WEST_3, "euw3-az1");
        zones.put(Region.EU_NORTH_1, "eun1-az1");
        zones.put(Region.CA_CENTRAL_1, "cac1-az1");
        zones.put(Region.SA_EAST_1, "sae1-az1");
        zones.put(Region.AF_SOUTH_1, "afs1-az1");
        return Collections.unmodifiableMap(new LinkedHashMap<>(zones));
    }

    public static AccountRegionalBucket resolved() {
        return resolved(Flavor.PLAIN);
    }

    public static AccountRegionalBucket resolvedVersioned() {
        return resolved(Flavor.VERSIONED);
    }

    public static AccountRegionalBucket resolvedExpress() {
        return resolved(Flavor.EXPRESS);
    }

    public static AccountRegionalBucket resolved(final Flavor flavor) {
        synchronized (LOCK) {
            IllegalStateException failure = FAILURE.get(flavor);
            if (failure != null) {
                throw new IllegalStateException(failure.getMessage(), failure);
            }
            AccountRegionalBucket cached = RESOLVED.get(flavor);
            if (cached != null) {
                return cached;
            }
            try {
                AccountRegionalBucket resolved = resolve(flavor);
                RESOLVED.put(flavor, resolved);
                return resolved;
            } catch (RuntimeException e) {
                IllegalStateException wrapped = e instanceof IllegalStateException
                        ? (IllegalStateException) e
                        : new IllegalStateException(e.getMessage(), e);
                FAILURE.put(flavor, wrapped);
                throw wrapped;
            }
        }
    }

    public static AwsCredentialsProvider credentials() {
        synchronized (LOCK) {
            if (CREDENTIALS == null) {
                CREDENTIALS = DefaultCredentialsProvider.create();
            }
            return CREDENTIALS;
        }
    }

    private static AccountRegionalBucket resolve(final Flavor flavor) {
        String keyPrefix = keyPrefixFrom(KEY_PREFIX_SETTING.getStringValue().orElse(null));
        Region region = resolveRegion();
        AccountRegionalBucket bucket =
                new AccountRegionalBucket(flavor, region, accountId(region)).withKeyPrefix(keyPrefix);
        ensureExists(bucket);
        LOG.info("real-S3 target: bucket {} (flavor {}, account {}, region {}, key prefix \"{}\")",
                bucket.name(), flavor, bucket.accountId(), region, keyPrefix);
        return bucket;
    }

    private static Region resolveRegion() {
        try {
            Region region = new DefaultAwsRegionProviderChain().getRegion();
            LOG.info("region {} resolved from the environment (AWS_REGION / profile)", region);
            return region;
        } catch (SdkException e) {
            LOG.info("no region configured in the environment, falling back to {} — set AWS_REGION"
                    + " to run the real-S3 tests elsewhere", FALLBACK_REGION);
            return FALLBACK_REGION;
        }
    }

    private static String accountId(final Region region) {
        try (StsClient sts = StsClient.builder()
                .region(region)
                .credentialsProvider(credentials())
                .httpClientBuilder(ApacheHttpClient.builder())
                .build()) {
            return sts.getCallerIdentity().account();
        } catch (SdkException e) {
            throw new IllegalStateException("Could not identify the AWS account for the real-S3"
                    + " tests via sts:GetCallerIdentity in " + region + ". These tests"
                    + " take credentials from the default chain: set AWS_PROFILE=<profile>, or"
                    + " refresh them (ada credentials update --account <id> --role <role>"
                    + " --once); or run the sweep with -PmockOnly to skip the real-S3 rows.", e);
        }
    }

    private static void ensureExists(final AccountRegionalBucket bucket) {
        try (S3Client s3 = S3Client.builder()
                .region(bucket.region())
                .credentialsProvider(credentials())
                .httpClientBuilder(ApacheHttpClient.builder())
                .build()) {
            if (bucket.flavor().directory()) {
                ensureOwnedDirectoryBucket(s3, bucket);
                return;
            }
            CreateBucketRequest.Builder create = CreateBucketRequest.builder()
                    .bucket(bucket.name())
                    .bucketNamespace(BucketNamespace.ACCOUNT_REGIONAL);
            if (!Region.US_EAST_1.equals(bucket.region())) {
                create.createBucketConfiguration(c -> c.locationConstraint(bucket.region().id()));
            }
            boolean created = true;
            try {
                s3.createBucket(create.build());
            } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException e) {
                LOG.info("bucket {} already exists", bucket.name());
                created = false;
            } catch (SdkException e) {
                throw new IllegalStateException("Could not create the account-regional bucket "
                        + bucket.name() + " in " + bucket.region() + ". The real-S3"
                        + " tests provision their own bucket, which needs s3:CreateBucket and"
                        + " s3:PutLifecycleConfiguration (plus s3:GetBucketVersioning and"
                        + " s3:PutBucketVersioning for the versioned one); run with -PmockOnly to"
                        + " skip them.", e);
            }
            if (created) {
                LOG.info("created bucket {}", bucket.name());
                expireObjects(s3, bucket);
            }
            if (bucket.versioned()) {
                ensureVersioned(s3, bucket);
            }
            ensureSseCAllowed(s3, bucket);
        }
    }

    static void ensureOwnedDirectoryBucket(final S3Client s3, final AccountRegionalBucket bucket) {
        String zoneId = bucket.zoneId().orElseThrow(IllegalStateException::new);
        CreateBucketRequest create = CreateBucketRequest.builder()
                .bucket(bucket.name())
                .createBucketConfiguration(c -> c
                        .location(l -> l.type(LocationType.AVAILABILITY_ZONE).name(zoneId))
                        .bucket(b -> b.type(BucketType.DIRECTORY)
                                .dataRedundancy(DataRedundancy.SINGLE_AVAILABILITY_ZONE)))
                .build();
        try {
            s3.createBucket(create);
            LOG.info("created directory bucket {} in zone {}", bucket.name(), zoneId);
        } catch (BucketAlreadyOwnedByYouException e) {
            LOG.info("directory bucket {} already exists and is owned by this account", bucket.name());
        } catch (BucketAlreadyExistsException e) {
            requireOwnedByThisAccount(s3, bucket, e);
        } catch (SdkException e) {
            throw new IllegalStateException("Could not create the S3 Express One Zone directory bucket "
                    + bucket.name() + " in " + bucket.region() + " (zone " + zoneId + "). The real-S3"
                    + " tests that use it provision it themselves, which needs"
                    + " s3express:CreateBucket, s3express:PutBucketPolicy and"
                    + " s3express:GetLifecycleConfiguration and s3express:PutLifecycleConfiguration on it,"
                    + " and s3express:CreateSession to use it; run with -PmockOnly to skip them.", e);
        }
        ensureDirectoryExpiry(s3, bucket);
    }

    private static void ensureDirectoryExpiry(final S3Client s3, final AccountRegionalBucket bucket) {
        try {
            s3.getBucketLifecycleConfiguration(b -> b.bucket(bucket.name()));
            return;
        } catch (S3Exception e) {
            if (e.awsErrorDetails() == null
                    || !"NoSuchLifecycleConfiguration".equals(e.awsErrorDetails().errorCode())) {
                throw e;
            }
        }
        allowLifecycleExpiration(s3, bucket);
        expireObjects(s3, bucket);
    }

    private static void requireOwnedByThisAccount(final S3Client s3, final AccountRegionalBucket bucket,
                                                  final SdkException alreadyExists) {
        try {
            s3.headBucket(b -> b.bucket(bucket.name()).expectedBucketOwner(bucket.accountId()));
        } catch (SdkException e) {
            IllegalStateException failure = new IllegalStateException("A directory bucket named "
                    + bucket.name() + " already exists, and HeadBucket with expected owner "
                    + bucket.accountId() + " was refused, so it is not this account's (or this identity"
                    + " lacks s3express:CreateSession on it). The tests do not write to a bucket they"
                    + " cannot show is theirs; delete or rename the bucket, or run in another region.", e);
            failure.addSuppressed(alreadyExists);
            throw failure;
        }
        LOG.info("directory bucket {} already exists and HeadBucket confirms account {} owns it",
                bucket.name(), bucket.accountId());
    }

    private static void allowLifecycleExpiration(final S3Client s3, final AccountRegionalBucket bucket) {
        String arn = "arn:aws:s3express:" + bucket.region().id() + ":" + bucket.accountId() + ":bucket/"
                + bucket.name();
        String policy = "{\"Version\":\"2012-10-17\",\"Statement\":[{"
                + "\"Sid\":\"AllowS3LifecycleToExpireObjects\","
                + "\"Effect\":\"Allow\","
                + "\"Principal\":{\"Service\":\"lifecycle.s3.amazonaws.com\"},"
                + "\"Action\":\"s3express:CreateSession\","
                + "\"Condition\":{\"StringEquals\":{\"s3express:SessionMode\":\"ReadWrite\"}},"
                + "\"Resource\":\"" + arn + "\"}]}";
        s3.putBucketPolicy(b -> b.bucket(bucket.name()).policy(policy));
        LOG.info("directory bucket {} lets S3 Lifecycle open ReadWrite sessions", bucket.name());
    }

    private static void ensureSseCAllowed(final S3Client s3, final AccountRegionalBucket bucket) {
        GetBucketEncryptionResponse enc;
        try {
            enc = s3.getBucketEncryption(b -> b.bucket(bucket.name()));
        } catch (S3Exception e) {
            if (e.awsErrorDetails() != null
                    && "ServerSideEncryptionConfigurationNotFoundError".equals(e.awsErrorDetails().errorCode())) {
                return;
            }
            LOG.warn("could not read the default-encryption configuration of bucket {} ({}); leaving it"
                            + " unchanged. Only the SSE-C repro needs it — that test will fail with a 403"
                            + " if SSE-C is blocked. Reading it needs s3:GetEncryptionConfiguration.",
                    bucket.name(), e.awsErrorDetails() == null ? e.toString() : e.awsErrorDetails().errorCode());
            return;
        }
        ServerSideEncryptionConfiguration config = enc.serverSideEncryptionConfiguration();
        if (config.rules().stream().noneMatch(AccountRegionalBucket::blocksSseC)) {
            return;
        }
        List<ServerSideEncryptionRule> rewritten = config.rules().stream()
                .map(r -> blocksSseC(r)
                        ? r.toBuilder()
                                .blockedEncryptionTypes(b -> b.encryptionType(EncryptionType.NONE))
                                .build()
                        : r)
                .collect(Collectors.toList());
        try {
            s3.putBucketEncryption(b -> b.bucket(bucket.name())
                    .serverSideEncryptionConfiguration(c -> c.rules(rewritten)));
        } catch (S3Exception e) {
            LOG.warn("could not permit SSE-C uploads on bucket {} ({}); the SSE-C repro will fail with a"
                            + " 403. Changing it needs s3:PutEncryptionConfiguration.",
                    bucket.name(), e.awsErrorDetails() == null ? e.toString() : e.awsErrorDetails().errorCode());
            return;
        }
        LOG.info("bucket {} now permits SSE-C uploads (blocked encryption types set to [NONE], was [SSE-C])",
                bucket.name());
    }

    private static boolean blocksSseC(final ServerSideEncryptionRule rule) {
        return rule.blockedEncryptionTypes() != null
                && rule.blockedEncryptionTypes().encryptionType().contains(EncryptionType.SSE_C);
    }

    private static void ensureVersioned(final S3Client s3, final AccountRegionalBucket bucket) {
        GetBucketVersioningResponse current =
                s3.getBucketVersioning(b -> b.bucket(bucket.name()));
        if (current.status() == BucketVersioningStatus.ENABLED) {
            return;
        }
        s3.putBucketVersioning(b -> b.bucket(bucket.name())
                .versioningConfiguration(c -> c.status(BucketVersioningStatus.ENABLED)));
        LOG.info("bucket {} now has versioning ENABLED (was {})",
                bucket.name(), current.status());
    }

    private static void expireObjects(final S3Client s3, final AccountRegionalBucket bucket) {
        String name = bucket.name();
        LifecycleRule.Builder rule = LifecycleRule.builder()
                .id("DeleteAfter" + EXPIRE_OBJECTS_AFTER_DAYS + "Days")
                .status(ExpirationStatus.ENABLED)
                .filter(LifecycleRuleFilter.builder().prefix("").build())
                .expiration(LifecycleExpiration.builder().days(EXPIRE_OBJECTS_AFTER_DAYS).build())
                .abortIncompleteMultipartUpload(AbortIncompleteMultipartUpload.builder()
                        .daysAfterInitiation(ABORT_INCOMPLETE_MPU_AFTER_DAYS).build());
        if (bucket.versioned()) {
            rule.noncurrentVersionExpiration(NoncurrentVersionExpiration.builder()
                    .noncurrentDays(EXPIRE_NONCURRENT_VERSIONS_AFTER_DAYS).build());
        }
        LifecycleRule built = rule.build();
        s3.putBucketLifecycleConfiguration(b -> b
                .bucket(name)
                .lifecycleConfiguration(c -> c.rules(Collections.singletonList(built))));
        LOG.info("bucket {} expires objects after {} days{}", name, EXPIRE_OBJECTS_AFTER_DAYS,
                bucket.versioned()
                        ? " and noncurrent versions after " + EXPIRE_NONCURRENT_VERSIONS_AFTER_DAYS
                        : "");
    }
}
