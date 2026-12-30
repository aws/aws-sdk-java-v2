 #### 👋 _Looking for changelogs for older versions? You can find them in the [changelogs](./changelogs) directory._
# __2.61.10__ __2026-12-30__
## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

## __AWS Signin__
  - ### Bugfixes
    - Fix DPoP proof timestamps to use the SDK signing clock so clock-skew correction is applied to AWS Sign-In token refresh requests.

## __Amazon Bedrock AgentCore Control__
  - ### Features
    - Prompt Caching support for custom evaluators

## __Amazon Connect Service__
  - ### Features
    - Amazon Connect now supports agent proficiency levels from 0 to 10. New SearchTaskTemplates API allows for users to search for task templates based on task template name, task template description, field names, and field descriptions. CreateTaskTemplate now supports tag-on-create capabilities.

## __Amazon EMR Containers__
  - ### Features
    - This feature adds managedLogs and the S3 log encryptionKeyArn to job template monitoring configuration.

## __Amazon SageMaker Service__
  - ### Features
    - Adds the SecurityConfig parameter to CreateHub and DescribeHub to encrypt hub content with a customer managed AWS KMS key. Adds the IncludedData parameter to DescribeHubContent. Set it to MetadataOnly to retrieve metadata without decrypt permission on the key (default AllData returns full content).

## __Apache 5 HTTP Client__
  - ### Performance Improvements
    - Reduced per-request allocation when copying request headers to the Apache 5 request.

# __2.61.9__ __2026-12-29__
## __AWS Elemental MediaPackage v2__
  - ### Features
    - This feature adds an option to MediaPackage v2 TS origin endpoints to write the SAMPLE-AES audio setup information and transport stream timestamp in a single ID3 tag in packed audio segments

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.
    - Upgrade commons-codec to 1.23.0

  - ### Performance Improvements
    - Improved the performance of SigV4 request signing.

## __Amazon Aurora DSQL__
  - ### Features
    - Adds support for major version upgrades in Amazon Aurora DSQL with UpdateCluster

## __Amazon Bedrock AgentCore__
  - ### Features
    - Adds a completionCode parameter to CompleteResourceTokenAuth. Pass back the single-use code that is appended to the authorization redirect, so that completing a session requires having received that redirect rather than only knowing the session URI.

## __Amazon Bedrock AgentCore Control__
  - ### Features
    - Amazon Bedrock AgentCore Gateway Lambda targets now support an optional propagatedHeadersEncoding setting which now optionally passes propagated headers and query parameters as strings to strongly typed functions.

## __Amazon Connect Service__
  - ### Features
    - Amazon Connect custom metrics can now read data from related event sources via RelatedEventSources and PrimaryEventSource in CreateMetric and UpdateMetricContent. DescribeMetric and SearchMetrics return them. GetMetricDataV2 adds SnapshotTimes to return select metrics at specific instants.

## __Amazon DynamoDB Enhanced Client__
  - ### Bugfixes
    - Fixed an issue where updateItem could write a value to a nested attribute path when an attribute name contained the internal `_NESTED_ATTR_UPDATE_` marker. Such names now cause updateItem to throw an IllegalArgumentException.

## __Amazon Neptune Graph__
  - ### Features
    - Adds support for updating replicaCount on provisioned graphs and updates validations for new fields introduced with Graph Sessions.

## __Application Migration Service__
  - ### Features
    - AWS Transform for migrations now returns the Availability Zone ID of each subnet in network migration mapper segment constructs, so you can see the zone that a subnet is placed in.

# __2.61.8__ __2026-12-28__
## __AWS CRT-based S3 Client__
  - ### Bugfixes
    - Fixed an issue in the AWS CRT-based S3 client where requests to Multi-Region Access Points were signed with SigV4 instead of SigV4A, so S3 rejected them with `AuthorizationHeaderMalformed` unless the client region matched the region S3 routed the request to. Multi-Region Access Point requests also no longer require `software.amazon.awssdk:http-auth-aws-crt` on the classpath. Requests to S3 on Outposts are now signed with SigV4A instead of SigV4.

## __AWS Elemental MediaConvert__
  - ### Features
    - This release adds final segment fill for HLS, DASH ISO, and CMAF outputs, border width for Dynamic Multiview, Duration and EndTime settings for motion image overlays, and support for the AS-10 MXF profile.

## __AWS Elemental MediaLive__
  - ### Features
    - Adds support for switching set IDs for CMAF ingest Outputs and AC4 Encode.

## __AWS SDK for Java v2__
  - ### Bugfixes
    - Improved redaction of sensitive data in SigV4 signer logging.

## __Agent Registry Control__
  - ### Features
    - Update API parameter public documentation.

## __Amazon Connect Service__
  - ### Features
    - This release makes AfterContactWorkTimeLimit optional and adds AfterContactWorkMode to AfterContactWorkConfig, letting agents enter after contact work always, never, or on demand per channel. Also adds AgentContactHandlingConfig to UpdateContact and DescribeContact .

## __Amazon S3__
  - ### Bugfixes
    - Fixed an issue in multipart `putObject` uploads of the Amazon S3 async client where some request bodies of unknown content length were not uploaded in full.

## __Amazon SageMaker Service__
  - ### Features
    - This release adds t3 instance types for SageMaker inference endpoints.

## __Amazon WorkSpaces__
  - ### Features
    - This release adds support for IAM roles for WorkSpaces. Use the new ModifyWorkspaceIamProperties API to set the IAM role for a WorkSpace or the default role for a directory, and the new IamProperties member to set a role when you create a WorkSpace.

## __Kiro Admin__
  - ### Features
    - Initial release of the Kiro Admin API, which lets administrators subscribe users and groups to Kiro subscription tiers, and manage credit pools and credit usage limits for their organization.

# __2.61.7__ __2026-12-23__
## __AWS Elemental MediaLive__
  - ### Features
    - This release adds the AribDynamicAudioTrack setting to AWS Elemental MediaLive audio descriptions, which updates input audio channel selection and AAC settings dynamically based on the audio mode signaled in ARIB STD-B39 VANC.

## __AWS MediaTailor__
  - ### Features
    - Add DASH tag processor function

## __AWS Resilience Hub V2__
  - ### Features
    - AWS Resilience Hub adds attributed resources to ListDependencies, the busiest resources whose DNS queries are attributed to each dependency, with the number of attributed resources per dependency and per data point.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Bugfixes
    - An exception thrown by a `MetricPublisher` no longer fails the API call or stops the remaining publishers from receiving the metrics. The SDK logs the first exception from each publisher class at WARN level and later ones at DEBUG level.
    - Fixed an issue where a retried API call reported `CredentialsFetchDuration` or `TokenFetchDuration` more than once in its API call metrics, which caused some metric publishers to fail the call. Each retry attempt now reports its own value in its `ApiCallAttempt` metrics.

## __Amazon Cognito Identity Provider__
  - ### Features
    - This release adds APIs that associate managed login branding and terms with multiple user pool clients and a MessageAction parameter on AdminResetUserPassword that lets administrators suppress the password-reset message so users receive a reset code only when they start password recovery themselves.

## __Amazon Elastic Compute Cloud__
  - ### Features
    - Adds new instance types to the InstanceType enum. T9g are burstable general-purpose instances. I9g and I9ge are storage-optimized and X9g and X9gd are memory-optimized. G7, Trn3, and P7 are accelerated computing instances. All are built on the AWS Nitro System.

## __Amazon Lightsail__
  - ### Features
    - This release adds the fullSnapshotSizeInBytes field to the GetDiskSnapshot, GetDiskSnapshots, GetInstanceSnapshot, and GetInstanceSnapshots API responses, which reports the full stored size of a snapshot in bytes.

## __Amazon SageMaker Service__
  - ### Features
    - Amazon SageMaker Batch Transform now supports G7 instances, powered by NVIDIA RTX PRO 4500 Blackwell Server Edition GPUs. They deliver highly cost-effective and powerful performance for generative AI inference.

## __AmazonConnectCampaignServiceV2__
  - ### Features
    - Amazon Connect Campaigns SDK update for task campaigns

# __2.61.6__ __2026-12-22__
## __AWS Account__
  - ### Features
    - This release adds three new API operations (GetMpaConfiguration, PutMpaConfiguration, and DeleteMpaConfiguration) to manage multi-party approval for an AWS Organizations management account. It also makes AccountId optional in the primary email operations when multi-party approval is enabled.

## __AWS Key Management Service__
  - ### Features
    - This release adds support for ML-DSA (Module-Lattice-Based Digital Signature Algorithm) data key pairs with the GenerateDataKeyPair and GenerateDataKeyPairWithoutPlaintext APIs in AWS KMS. ML-DSA, as specified in NIST FIPS 204, is a post-quantum digital signature algorithm.

## __AWS Multi-party Approval__
  - ### Features
    - Multi-party approval now blocks deletion of an approval team while an integrated AWS service still depends on it, and reports which service blocked the request to end customers.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.
    - Upgrade Jackson to 2.21.10

  - ### Performance Improvements
    - Reduced the per-request CPU time and allocation of building the User-Agent header by reusing the header value across requests of a client.

## __AWS Security Token Service__
  - ### Bugfixes
    - Fixed `WebIdentityTokenFileCredentialsProvider` and profiles that use `web_identity_token_file` failing with `UnsupportedOperationException` when the retry mode is set to `adaptive`. In that case `DefaultCredentialsProvider` skipped web identity credentials and used a later provider in the chain, such as the instance profile.

## __Amazon Aurora DSQL__
  - ### Features
    - Adds support for ephemeral clusters and early-access features in Amazon Aurora DSQL, including creating a cluster on a preview major version. Adds ephemeral, earlyAccess, and versions to CreateCluster requests and to CreateCluster and GetCluster responses.

## __Amazon Bedrock AgentCore__
  - ### Features
    - Deprecates the legacy Amazon Bedrock AgentCore Registry SearchRegistryRecords operation, which reached end of support on 2026-10-30. Use AWS Agent Registry instead.

## __Amazon Bedrock AgentCore Control__
  - ### Features
    - Deprecates the legacy Amazon Bedrock AgentCore Registry operations for registries and registry records, which reached end of support on 2026-10-30. Use AWS Agent Registry instead.

## __Amazon CloudFront__
  - ### Bugfixes
    - `CloudFrontUtilities` now logs a one-time warning when a signed URL or signed cookies with a custom policy are created from a `resourceUrl` that contains `*` and no `resourceUrlPattern` is set. CloudFront treats `*` in the policy resource as a wildcard.

## __Amazon Connect Service__
  - ### Features
    - Amazon Connect Customer now offers 14 public APIs to create, manage, and search analytics dashboards and widgets. You can use these APIs to create dashboards and widgets in bulk, keep their definitions consistent across instances, and manage them in your existing CI-CD workflows.

## __Amazon Elastic Compute Cloud__
  - ### Features
    - Add nlb to IpamPolicyResourceType.

## __S3 Transfer Manager__
  - ### Bugfixes
    - Improve how LoggingTransferListener logs transfer failures.

# __2.61.5__ __2026-12-21__
## __AWS Continuum__
  - ### Features
    - Adds optional accessToken to GitHubConfiguration in CreateIntegration for GitHub fine-grained access tokens. Adds optional sourceRepository to GetCodeFinding, ListCodeFindings, GetCodeIssue and ListCodeIssues. Enables tagging for Continuum environments and collectors.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.
    - Upgrade Netty to 4.1.142
        - Contributed by: [@philippus](https://github.com/philippus)

## __AWS SecurityHub__
  - ### Features
    - Introducing AWS Security Hub Extended Auto Deployment, which lets you set up an Extended plan partner product and deploy its security capabilities to the accounts in your organization from Security Hub, with deployment status in one place.

## __Amazon Omics__
  - ### Features
    - Adds the resourceDigestsUri field to GetRun, a presigned URL to a file that lists the digest of every input of a run started with parametersUri. Adds the parametersUri field to the per-run settings of StartRunBatch, so each run in a batch can read its parameters from a file in Amazon S3.

## __Amazon Route 53 Resolver__
  - ### Features
    - Documentation updates for Route 53 Resolver on Outposts and DNS Firewall AutoAllowlist.

## __Amazon SNS Message Manager__
  - ### Bugfixes
    - Escape control characters in SnsMessageManager log output.

## __Amazon WorkSpaces__
  - ### Features
    - Adds SelectedSnapshotTimestamp to RestoreWorkspace and RebuildWorkspaces, so customers can restore or rebuild a WorkSpace from a specific snapshot. DescribeWorkspaceSnapshots now returns when each snapshot expires and how it differs from the current WorkSpace.

## __Connect Health__
  - ### Features
    - Amazon Connect Health adds baseSectionsToInclude to CustomTemplate. A custom note template can now keep some or all standard sections of its base template and only give instructions for sections it rewrites or adds.

## __Security Incident Response__
  - ### Features
    - Update public SDK docs to remove internal comments.

## __Contributors__
Special thanks to the following contributors to this release: 

[@philippus](https://github.com/philippus)
# __2.61.4__ __2026-12-18__
## __AWS CloudFormation__
  - ### Features
    - AWS CloudFormation ListStacks now returns AliasName in each StackSummary, so you can identify the alias associated with each stack directly from the list results.

## __AWS IAM CODA__
  - ### Features
    - This release removes the optional Message and StatusReason members from AWS IAM CODA delegation operations and responses. It also removes ExpiresAt from capability grant responses. Use the delegation's ExpiresAt instead.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Documentations
    - Added Javadoc explaining the `UNKNOWN_TO_SDK_VERSION` constant of generated enums.

## __Amazon Polly__
  - ### Features
    - Added support for the new voices - Gergely (hu-HU), Kieran (en-GB), Lubomir (sk-SK), Maitane (eu-ES), Nick (en-GB), Sadie (en-GB), Spencer (en-GB) and Tereixa (gl-ES). They are available as a Generative voices only.

## __Amazon SNS Message Manager__
  - ### Bugfixes
    - Fixed SNS message certificate validation in the me-west-1 and sa-west-1 Regions.

## __Amazon SageMaker Service__
  - ### Features
    - Adds ClusterConfig to ComputeSpec in CreateAIRecommendationJob, so recommendations can be benchmarked on an existing SageMaker HyperPod cluster.

# __2.61.3__ __2026-12-17__
## __AWS CodeDeploy__
  - ### Features
    - Adds support for queuing CodeDeploy deployments when a deployment group already has a deployment in progress.

## __AWS Continuum__
  - ### Features
    - Minor model reformatting, no functional change

## __AWS DevOps Agent Service__
  - ### Features
    - AWS DevOps Agent is now AWS Ops Agent. This release updates the service name in the SDK and API documentation. Service identifiers, endpoints, and SDK client names are unchanged.

## __AWS Identity and Access Management__
  - ### Features
    - Add `IamClient.create()` and `IamAsyncClient.create()`, which build a client using the default region and credentials provider chains, as other service clients do.
    - Documentation update - AcquireRole returns an existing role created from the same template, or creates one if none exists.

## __AWS Invoicing__
  - ### Features
    - Add Jaggaer as an AWS-supported 3rd party procurement portal.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Bugfixes
    - Improved redaction of sensitive data in the `toString()` output of generated model classes.

## __AWS Single Sign-On Admin__
  - ### Features
    - AWS IAM Identity Center now returns DelegatedAdministrator information in the DescribeInstance response, providing the account ID of the delegated administrator registered for an organization instance.

## __Amazon Aurora DSQL__
  - ### Features
    - Added support for Amazon Aurora DSQL multi-Region clusters across three Regions, with no witness Region. Adds the multiRegionEnabled parameter to multiRegionProperties in CreateCluster and UpdateCluster.

## __Amazon CloudFront__
  - ### Features
    - CloudFront now returns StatusReasonCode and StatusReason on the domains of a distribution tenant, which explain why a domain is active or inactive and which certificate, if any, CloudFront uses to serve it over HTTPS.

## __Amazon CloudWatch Logs__
  - ### Features
    - Adds OTLP endpoint support for CloudWatch Logs subscription filters which enables users to deliver Logs and Traces stored in CloudWatch to OTLP compatible endpoints.

## __Amazon Connect Cases__
  - ### Features
    - This release lets you use names in place of IDs for fields, templates, layouts, and case rules, and reference IDs in place of case IDs. CreateCase and UpdateCase now accept top-level title, status, and customerId, GetCase can return all fields, and SLAs can have up to 50 target values.

## __Amazon GameLift__
  - ### Features
    - Amazon GameLift Servers now adds support for server SDK 5 and managed container fleets in the Amazon Web Services China Regions.

## __IAM Toolbox__
  - ### Features
    - AWS IAM adds the TestRequestAuthorizationPolicies operation to test the effect of IAM policy updates in Access Troubleshooter.

# __2.61.2__ __2026-12-16__
## __AWS Billing__
  - ### Features
    - Adds ServiceQuotaExceededException to TagResource, returned when a resource has too many tags. Updates the ListBillingViewSegments documentation to list the supported billing view types.

## __AWS Certificate Manager__
  - ### Features
    - AWS Certificate Manager now supports the Automatic Certificate Management Environment (ACME) protocol in the AWS China (Beijing) and AWS China (Ningxia) Regions.

## __AWS Clean Rooms Service__
  - ### Features
    - This release adds support for the CR.8X worker type for PySpark jobs (32 vCPU).

## __AWS CodeBuild__
  - ### Features
    - Adding Lambda MicroVM as a new compute Option in AWS CodeBuild

## __AWS Lambda__
  - ### Features
    - AWS Lambda durable functions now supports stopping durable executions in bulk. The new StopDurableExecutionsByFunction API starts a background job that you can track with GetDurableExecutionJob and ListDurableExecutionJobs and cancel with CancelDurableExecutionJob.

## __AWS Proton__
  - ### Removals
    - Remove end-of-life service client: `proton`

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Bugfixes
    - Generate equalsBySdkFields and toString methods as separate statements, preventing Java compiler stack overflows for large service structures.

## __AWSDeadlineCloud__
  - ### Features
    - AWS Deadline Cloud now tracks worker compute costs that accrue outside of job sessions, including worker startup, shutdown, and idle time between sessions. Customer can see idle worker costs shown separately from in-session costs in Usage Explorer.

## __Amazon Bedrock AgentCore Control__
  - ### Features
    - You can now configure when AgentCore Identity refreshes access tokens for custom OAuth2 credential providers based on the configured refreshBeforeExpirySeconds value.

## __Amazon CloudWatch Logs__
  - ### Features
    - Adds OTLP endpoint support for CloudWatch Logs subscription filters which enables users to deliver Logs and Traces stored in CloudWatch to OTLP compatible endpoints

## __Amazon EC2 Container Service__
  - ### Features
    - Managed Instances now lets you configure the volume type, IOPS, and throughput of the Amazon EBS data volume on each instance. Match storage performance to your containerized workloads, speeding up I-O-intensive apps while avoiding paying for performance you don't need.

## __Amazon Elastic Compute Cloud__
  - ### Features
    - Amazon EC2 adds support for setting the maximum number of inbound or outbound rules for each security group, overriding the account-level quota. Set the MaxRules parameter with CreateSecurityGroup or the new ModifySecurityGroupAttribute API, and use ResetSecurityGroupAttribute to remove it.

## __Amazon Lookout for Equipment__
  - ### Removals
    - Remove end-of-life service client: `lookoutequipment`

## __Amazon Route 53__
  - ### Features
    - Amazon Route 53 now supports the South America (Chile) Region (sa-west-1) for latency records, geoproximity records, and private DNS for Amazon VPCs in that region.

## __Amazon SageMaker Service__
  - ### Features
    - Adds numeric performance targets to SageMaker AI recommendation jobs. In CreateAIRecommendationJob, set a target for latency, throughput or cost per million tokens and cap accelerators per instance type. Each recommendation reports whether it meets the target, its estimated cost and routing.

## __Amazon Simple Email Service__
  - ### Features
    - Adds the GetHealth, GetRecommendation, UpdateRecommendation, ListRecommendationEvents and CreateDnsSetupUrl APIs, adds contact attribute schemas to the CreateContactList and UpdateContactList APIs, and adds contact attribute filters to the ListContacts API.

## __Payment Cryptography Data Plane__
  - ### Features
    - Adds a stored PIN block comparison method to VerifyPinData, which verifies a PIN by comparing the incoming encrypted PIN block with a stored encrypted PIN block. Supports ISO Format 0, 3, and 4 PIN blocks, including mixed formats.

# __2.61.1__ __2026-12-15__
## __AWS DevOps Agent Service__
  - ### Features
    - Adds notification policies. Set notificationPolicy on AssociateService or UpdateAssociation to turn off an integration's notifications or filter them by priority, triage outcome and source.

## __AWS Glue__
  - ### Features
    - Adds NullCount and TailCount to DistributionData in AWS Glue Data Quality results. NullCount reports the number of null values in the column, and TailCount reports the number of values outside the listed categories of a categorical distribution.

## __AWS IAM CODA__
  - ### Features
    - Introducing AWS IAM CODA, a multi-account access service that lets service providers operate across customer accounts and AWS Organizations through customer-approved delegations.

## __AWS IAM CODA Access__
  - ### Features
    - Introducing AWS IAM CODA Access, which gives service providers scoped, short-term access to the customer accounts delegated to them, with CloudTrail audit visibility.

## __AWS Marketplace Agreement Service__
  - ### Features
    - Support for PrincipalPurchaseAgreement type and Commitment term

## __AWS Marketplace Catalog Service__
  - ### Features
    - This release enhances the ListEntities API to support  EntityId, Name, ReleaseDate, AvailabilityEndDate, BuyerAccounts, State, LastModifiedDate, TargetAgreementId, TargetAgreementIntent, AcceptanceStrategy  filters for the Principal Offer entity type.

## __AWS Marketplace Discovery__
  - ### Features
    - Added GetPrincipalOffer and GetPrincipalOfferTerms APIs to retrieve principal offers and their terms, and BatchGetProduct and BatchGetOffer APIs for batch retrieval.ListPurchaseOptions now returns principal offers, GetOfferTerms added commitment terms, and ListFulfillmentOptions added access models.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.
    - Upgrade Netty to 4.1.140

  - ### Bugfixes
    - Fixed an issue where retrying a request with a body from `AsyncRequestBody.fromInputStream` could reset the stream while the previous attempt was still reading it. A retry now waits up to 10 seconds for that read to finish, and fails with `NonRetryableException` if it does not.

## __AWS SecurityHub__
  - ### Features
    - This release adds the UpdateSecurityHubV2 operation to change a  Security Hub plan, and adds the SecurityHubPlan parameter to the EnableSecurityHubV2 and DescribeSecurityHubV2 operations.

## __AWS Systems Manager for SAP__
  - ### Features
    - Deprecated the AppRegistryArn field in the GetApplication request and in the Application object. Use ApplicationId or ApplicationArn in requests, and Id or Arn in responses.

## __Amazon AppStream__
  - ### Features
    - Adds WNO (Workspace Network Optimizer) Stack Level Setting to Workspaces Applications

## __Amazon Bedrock AgentCore__
  - ### Features
    - Adds enableScopeDiscovery to the shared OAuth credential provider configuration. Scope discovery isn't supported for outbound authentication from a harness to a gateway.

## __Amazon Bedrock AgentCore Control__
  - ### Features
    - Adds listingFailureMode to gateway MCP configurations to skip targets that fail during list operations. Adds enableScopeDiscovery to discover the OAuth scopes that an MCP server target requires.

## __Amazon Connect Service__
  - ### Features
    - This release adds ChannelsConfig to UpdateTrafficDistribution and GetTrafficDistribution, and CaseReferenceId, a unique identifier for a case, to the CaseEntry object in the Cases field of the Contact object returned by DescribeContact.

## __Amazon DynamoDB Enhanced Client__
  - ### Bugfixes
    - Fix projection expressions for nested paths containing list indexes so ExpressionAttributeNames map base attribute names and list dereferences remain in the projection expression.

## __Amazon Pinpoint SMS Voice V2__
  - ### Features
    - Added the PartiallyApproved value to RegistrationVersionStatus, which indicates that some, but not all, carriers approved the registration. Added the Archived value to RegistrationStatus, which is used to mark a registration which has not had any activity for a long period of time.

## __Amazon Relational Database Service__
  - ### Features
    - Adds the KmsKeyId parameter to RestoreDbInstanceFromDbSnapshot and RestoreDbInstanceToPointInTime RDS APIs. This will allow for applicable source snapshot resources to specify a different encryption context onto the restoring target instance, independent of the original encryption context and key.

## __Amazon SageMaker Service__
  - ### Features
    - Adds EventBridgeConfiguration to the ApplicationConfig of SageMaker Partner AI Apps, so customers can choose the Amazon EventBridge event bus that a Comet app publishes alert events to.

## __CloudWatch Observability Admin Service__
  - ### Features
    - Enablement for AWS Config Configuration Recorder via Observability Admin Telemetry Rule for account and organization level.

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

