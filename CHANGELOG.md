 #### 👋 _Looking for changelogs for older versions? You can find them in the [changelogs](./changelogs) directory._
# __2.61.0__ __2026-12-14__
## __AWS CRT HTTP Client__
  - ### Bugfixes
    - Report a failure to open a socket for an HTTP/1.1 connection because the process has run out of file descriptors (`AWS_ERROR_MAX_FDS_EXCEEDED`) as an `IOException`, like other connection failures that happen before the request is sent. The message now suggests reusing SDK clients, closing response streams, lowering `maxConcurrency`, or raising the process file descriptor limit. The `HttpException` is now the cause of that `IOException` instead of the direct cause, so code that checks only the direct cause for `HttpException` should check the full cause chain.

## __AWS Continuum__
  - ### Features
    - Adds support for Continuum for penetration testing in the Continuum SDK

## __AWS Cost Explorer Service__
  - ### Features
    - Adds the SERVICE dimension and product attributes to Cost Category rules, for categorizing costs by service name and by Amazon Bedrock model, provider, inference type, and feature.

## __AWS License Manager__
  - ### Features
    - Documentation update release for AWS service

## __AWS License Manager Linux Subscriptions__
  - ### Features
    - Documentation update release for AWS service

## __AWS Network Firewall__
  - ### Features
    - Adds support for Logical Operators in Container Associations. Customer can now combine conditions with AND, OR and NOT to build more precise filters and rules.

## __AWS Resilience Hub V2__
  - ### Features
    - Adding support for custom test templates and on-demand test reports in AWS Resilience Hub.

## __AWS SDK for Java v2__
  - ### Features
    - Added `IdentityProvider.invalidate(identity)`, a default no-op that the SDK calls when a service rejects the identity with an authentication error; the SDK's caching credential providers mark matching credentials for refresh, and wrapper providers should delegate it. `SelectedAuthScheme` now carries the resolving `IdentityProvider` and has a builder; its three-argument constructor is deprecated.
    - Because credentials are resolved again for each retry attempt, `CoreMetric.CREDENTIALS_FETCH_DURATION` and `TOKEN_FETCH_DURATION` are now reported once per attempt rather than once per API call, and async clients run retry attempts on the `FUTURE_COMPLETION_EXECUTOR` instead of the client's scheduled executor. Custom credential providers that do not cache are called once per attempt.
    - Credential provider refresh configuration: `prefetchTime()` on `StsCredentialsProvider`, `SsoCredentialsProvider` and `LoginCredentialsProvider` now returns `null` when not configured, because the advisory refresh window is computed from the credential lifetime. These providers, `InstanceProfileCredentialsProvider`, `ContainerCredentialsProvider` and `ProcessCredentialsProvider` now reject a `staleTime` greater than `prefetchTime` with `IllegalArgumentException`. Added `InstanceProfileCredentialsProvider.Builder.prefetchTime`, `ContainerCredentialsProvider.Builder.staleTime`/`prefetchTime` and `ProcessCredentialsProvider.Builder.staleTime`/`prefetchTime`; `ProcessCredentialsProvider.Builder.credentialRefreshThreshold` is deprecated in favor of `prefetchTime`.
    - Supported AWS credential providers now continue using cached credentials after refresh failures and retry refresh with backoff. Requests rejected with `ExpiredToken` or `ExpiredTokenException` now invalidate cached credentials and are retried, with credentials resolved again for each retry attempt. This improves resilience to temporary credential source outages. Credential refresh also uses standard refresh windows. During an outage, requests may reach the service and return authentication errors instead of failing client-side during credential refresh. See https://docs.aws.amazon.com/sdkref/latest/guide/feature-credential-refresh.html for details and the full list of providers.
    - Updated endpoint and partition metadata.

  - ### Performance Improvements
    - Improved the performance of SigV4 request signing.

## __AWS Sign-In Service__
  - ### Bugfixes
    - `LoginCredentialsProvider` now defaults `asyncCredentialUpdateEnabled` to false, matching its documented behavior and the other credential providers. Credential refreshes happen on the calling thread unless the option is enabled explicitly.

## __AWSDeadlineCloud__
  - ### Features
    - Adds support for multi-Region fleets. Service-managed fleets can launch workers in additional AWS Regions when Amazon EC2 capacity is unavailable, queues can store job attachments in those Regions, and usage statistics can be grouped by Region.

## __Amazon Aurora DSQL__
  - ### Features
    - Update the documentation of the point-in-time recover feature.

## __Amazon Detective__
  - ### Features
    - Documentation update release for AWS service

## __Amazon Elastic Kubernetes Service__
  - ### Features
    - Adds the PlatformVersionUpdate update type and the PreviousPlatformVersion update parameter to the Amazon EKS ListUpdates and DescribeUpdate APIs.

## __Amazon Interactive Video Service Chat__
  - ### Features
    - Documentation update release for AWS service

## __Amazon Kinesis Analytics__
  - ### Features
    - Documentation update release for AWS service

## __Amazon Omics__
  - ### Features
    - Amazon HealthOmics adds support for task level VPC Configurations

## __Amazon Route 53__
  - ### Features
    - Add paginator for ListHostedZonesByVPC API

## __Amazon SageMaker Service__
  - ### Features
    - Add support for DetailedObservabilityConfig in SageMaker AI Training Jobs to publish detailed GPU (DCGM), host, network, and NCCL OpenTelemetry metrics from training instances to Amazon CloudWatch

## __Amazon Simple Storage Service__
  - ### Features
    - Update the GetPart API reference, that objects in Archive Access tier or Deep Archive Access tier of the Intelligent Tiering storage class specifically are not supported.

## __Amazon VPC Lattice__
  - ### Features
    - Amazon VPC Lattice now supports mutable max request duration on VPC Lattice Services

## __CloudWatch Observability Admin Service__
  - ### Features
    - Added new TagFieldSpecifications field support in VPCFlowLogParameters for Observability Admin Telemetry Rule for account and organization level

## __Inspector Scan__
  - ### Features
    - Adds optional scanDuplicates, truncated, and useVendorAdvisories parameters to the ScanSbom request.

## __Netty NIO HTTP Client__
  - ### Bugfixes
    - Fail a request with the underlying error, instead of a connection acquire timeout, when the first connection to an endpoint fails immediately, for example because a socket cannot be opened. With more than one event loop thread, this happened only when the failure was reported on the connection pool's own event loop thread.
    - Report a failure to open or configure a socket, such as `ChannelException: Failed to open a socket.` caused by `Too many open files`, as an `IOException`, like other connection failures that happen before the request is sent. The message now suggests reusing SDK clients, closing response streams, lowering `maxConcurrency`, or raising the process file descriptor limit. The `ChannelException` is now the cause of that `IOException` instead of the direct cause, so code that checks only the direct cause for `ChannelException` should check the full cause chain.

## __Payment Cryptography Control Plane__
  - ### Features
    - Adds new TR-31 key usage 11 to CreateKey and ImportKey, for keys used to derive DK (ZKA) PIN, MAC and data session keys.

## __Payment Cryptography Data Plane__
  - ### Features
    - Adds support for DK (ZKA) session key derivation to the GenerateMac, VerifyMac, EncryptData and DecryptData APIs, and DK (ZKA) PAC session key derivation to the TranslatePinData API.

