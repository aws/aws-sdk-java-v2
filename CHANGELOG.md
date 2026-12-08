 #### 👋 _Looking for changelogs for older versions? You can find them in the [changelogs](./changelogs) directory._
# __2.60.2__ __2026-12-08__
## __AWS Elemental MediaLive__
  - ### Features
    - AWS Elemental MediaLive adds motion graphics overlays for Smart crop outputs, letting you render separate HTML graphics on smart-cropped video descriptions.

## __AWS Invoicing__
  - ### Features
    - Adds the GetEinvoiceDocument operation, which returns one of your e-invoices as a document in a standard e-invoicing format, and adds the CUSTOM procurement portal option with optional contacts for procurement portal preferences.

## __AWS Lambda__
  - ### Features
    - Added ResourceConflictException to the RemovePermission API error list, returned when concurrent policy updates conflict. Added InvalidParameterValueException to the GetAccountSettings API error list, returned when a request is malformed.

## __AWS Resilience Hub V2__
  - ### Features
    - AWS Resilience Hub adds resilience scores for services, with configurable weights and thresholds, score history, and the score on each service. It also adds the "Failed to complete" test run status and a reasonCode field explaining why a test run did not pass.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Bugfixes
    - Improve query parameter parsing performance when converting CRT-signed requests.

## __Amazon Connect Contact Lens__
  - ### Features
    - Amazon Connect Contact Lens real-time analysis now returns automated interaction summaries, interaction stage, and DTMF or voice input type for self-service IVR segments.

## __Amazon Elastic VMware Service__
  - ### Features
    - Amazon EVS adds support for the i7ie.metal-24xl EC2 bare metal instance type for self-deployed VMware Cloud Foundation environments. This instance type uses local NVMe instance storage with vSAN, like i7i.metal-24xl.

## __Amazon S3 Tables__
  - ### Features
    - Adds support for Amazon CloudWatch metrics for S3 Tables replication. PutTableBucketReplication and PutTableReplication now support a metrics configuration for each replication destination, and GetTableBucketReplication and GetTableReplication return it.

## __Amazon SageMaker Service__
  - ### Features
    - Adds HiddenSpaceFeatures to StudioWebPortalSettings, letting administrators hide the remote access, space templates, and share-with-domain options in SageMaker Studio.

## __Startups__
  - ### Features
    - Initial release of the AWS Startups service

# __2.60.1__ __2026-12-07__
## __AWS Assurance__
  - ### Features
    - Minor formatting updates - no functional change

## __AWS CloudHSM V2__
  - ### Features
    - Add PENDING ROLLBACK as a possible CloudHSM Cluster state

## __AWS Ground Station__
  - ### Features
    - Provides ability for customers to specify signal bandwidth in their UplinkSpectrumConfig for their AntennaUplinkConfig. Added dataflowId to DescribeContact, and DescribeContactVersion API calls.

## __AWS Identity and Access Management__
  - ### Features
    - Updates length limits for IdentityCenterInstanceArn and IdentityStoreArn, and AWS service reference information for identity provider deletion, delegation requests, and agent and workload identity.

## __AWS Organizations__
  - ### Features
    - This release adds one-time passcode verification for organization invitations. It introduces the ResendOneTimePasscode API and an optional OneTimePasscode parameter for AcceptHandshake.

## __AWS Parallel Computing Service__
  - ### Features
    - Change API Reference Documentation for JobSubmitPlugin name

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Bugfixes
    - Escape control characters in log messages that include HTTP requests, file paths, provider names, exceptions, or metric data. Exceptions that contain control characters are attached to log events as a sanitized wrapper whose message starts with the original exception class.
    - Fixed Netty streaming response subscribers not receiving an error when Content-Length validation fails. [#7465](https://github.com/aws/aws-sdk-java-v2/issues/7465)
        - Contributed by: [@huong8373tt-beep](https://github.com/huong8373tt-beep)

## __AWS Security Token Service__
  - ### Features
    - AssumeRoleWithWebIdentity no longer requires the RoleSessionName parameter, and now reads optional RoleSessionName and SessionDuration claims from the OpenID Connect identity token, letting an identity provider name and time-limit the session it issues.

## __AWS Storage Gateway__
  - ### Features
    - Adds LDAPS support for S3 File Gateway connections to Active Directory. Use the new UpdateSMBLdapsSettings API to switch directory traffic to LDAPS and upload your CA certificate bundle. DescribeSMBSettings now returns the LDAP transport and each stored certificate's common name, issuer and expiry.

## __Amazon Chime SDK Voice__
  - ### Features
    - Amazon Chime SDK Voice Connector write operations now list ConflictException as a possible error when concurrent updates to the same Voice Connector conflict.

## __Amazon Connect Service__
  - ### Features
    - Adds RegionalAccessUrl to DescribeInstance replication status summaries for Amazon Connect Global Resiliency instances.

## __Amazon S3__
  - ### Bugfixes
    - Escape control characters in multipart upload IDs, request ranges, annotation names, and exceptions before writing log messages.

## __Amazon SQS__
  - ### Bugfixes
    - Escape control characters in queue URLs and exceptions before writing visibility-reset log messages.

## __Amazon SageMaker Service__
  - ### Features
    - SageMaker Training Plans can now be used with multiple SageMaker resource types

## __Amazon WorkSpaces__
  - ### Features
    - Adds an optional AgenticManagementMode to agentic persona configurations, so customers can choose whether Amazon or the customer manages the agent on WorkSpaces created from them. If omitted, the persona configuration is Amazon managed.

## __Netty NIO HTTP Client__
  - ### Bugfixes
    - Escape control characters in the request and exception logged when a request fails.

## __Partner Central Account API__
  - ### Features
    - Adds business plan APIs to AWS Partner Central. Partners can create and manage business plans with plan items and attachments, link plan items to opportunities and Demand Generator campaigns, submit plans for AWS review, and choose whether AWS can make changes to their plans.

## __Redshift Data API Service__
  - ### Features
    - Documentation updates for using the Amazon Redshift Data API on Amazon Redshift Serverless with express configuration

## __S3 Transfer Manager__
  - ### Bugfixes
    - Escape control characters in exceptions logged when aborting a multipart upload fails.

## __Contributors__
Special thanks to the following contributors to this release: 

[@huong8373tt-beep](https://github.com/huong8373tt-beep)
# __2.60.0__ __2026-12-04__
## __AWS Control Catalog__
  - ### Features
    - Documentation update release for AWS service

## __AWS Elemental MediaLive__
  - ### Features
    - AWS Elemental MediaLive adds a visibility mask (Vmask) profile with presets for Irdeto AB watermarking on CMAF Ingest and MediaPackage v2 outputs, adds frequency mode and initial offset controls to the Custom profile, and adds support for Dolby Vision profile 8.4 (HLG) in H.265 outputs.

## __AWS Ground Station__
  - ### Features
    - Documentation update release for AWS service

## __AWS Health Imaging__
  - ### Features
    - Documentation update release for AWS service

## __AWS Invoicing__
  - ### Features
    - Add Zip as an AWS-supported 3rd party procurement portal.

## __AWS Marketplace Catalog Service__
  - ### Features
    - This release enhances the ListEntities API to support new filter value of Amend for TargetAgreementIntent for the Offer entity type.

## __AWS Marketplace Reporting Service__
  - ### Features
    - This release adds data subscription APIs to Marketplace Reporting. Sellers can create and manage subscriptions that deliver their marketplace reporting datasets to an Amazon S3 bucket they own.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

  - ### Bugfixes
    - Fixed an issue where `ResponseInputStream` could abort the connection after reading had started, which could result in a truncated response body. Reads from a stream that was aborted by its first-read timeout now throw an `IOException` that names the timeout. Previously the result depended on the HTTP client.
    - Fixed an issue where an async client could apply a late response from a timed-out request attempt to its retry.

## __AWS Wickr Admin API__
  - ### Features
    - Adds support for tagging AWS Wickr networks through the Wickr Admin SDK, including tag-on-create and operations to add, remove, and list resource tags.

## __Amazon CloudWatch Application Insights__
  - ### Features
    - Documentation update release for AWS service

## __Amazon Connect Customer Profiles__
  - ### Features
    - Amazon Connect Customer Profiles now supports domain replication for Amazon Connect Global Resiliency. Use CreateDomainReplicaDefinition, GetDomainReplicaDefinition, UpdateDomainReplicaDefinition, and ListDomainReplicaDefinitions to replicate a domain's configuration to the paired Region.

## __Amazon Connect Service__
  - ### Features
    - Updating workspace visibility in docs for end customer workspace launch

## __Amazon Elastic File System__
  - ### Features
    - We are changing the encryption controls for new file systems to always create encrypted file systems. Starting in December 2026, all new file systems created will be encrypted.

## __Amazon QuickSight__
  - ### Features
    - Adds support for new capability configurations.

## __Apache 5 HTTP Client__
  - ### Bugfixes
    - Stop including the request's Content-Type header value in the warning logged when it cannot be parsed.

## __AppFabric__
  - ### Features
    - Documentation update release for AWS service

## __Connect Health__
  - ### Features
    - Documentation update for EncounterContext.unstructuredContext. The description now covers its two uses, background context the service uses to generate the clinical documentation after the session, and the optional periodontal exam setup block for real-time periodontal chart events (preview).

## __Partner Central Analytics API__
  - ### Features
    - This release adds the Partner Central Analytics API. AWS Partners can create and manage data subscriptions that deliver Partner Central analytics datasets to an Amazon S3 bucket they own.

