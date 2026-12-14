 #### 👋 _Looking for changelogs for older versions? You can find them in the [changelogs](./changelogs) directory._
# __2.60.4__ __2026-12-10__
## __AWS End User Messaging__
  - ### Features
    - AWS End User Messaging now supports agreements. Use ListAgreements and GetAgreement to view terms, and CreateAgreementAcceptance, GetAgreementAcceptance, ListAgreementAcceptances, UpdateAgreementAcceptance, and DeleteAgreementAcceptance to manage your acceptance.

## __AWS End User Messaging Social__
  - ### Features
    - AWS End User Messaging Social now supports WhatsApp business usernames. Use UpdateWhatsAppUsername, ListWhatsAppUsernameSuggestions, and DeleteWhatsAppUsername to set, suggest, and remove a username. GetLinkedWhatsAppBusinessAccountPhoneNumber now returns the phone number's username.

## __AWS Marketplace Agreement Service__
  - ### Features
    - This release adds invoiceDescription and invoiceId to the AWS Marketplace payment request APIs. Variable payment terms now return paymentRequestApprovalStrategies. GetAgreementRequestApprovalPlans returns the policySource of each buyer approval plan, and organization admins can now call it.

## __AWS Marketplace Discovery__
  - ### Features
    - GetOffer API now returns seller compliance documents by country, GetOfferTerms API adds payment request approval strategies to variable payment terms, and ListFulfillmentOptions API adds RTB Fabric Module, ECR Public, Data as a Service, and VPC SSE Connect fulfillment options.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

## __Amazon Athena__
  - ### Features
    - Marks the AuthToken fields returned by GetSessionEndpoint and CreatePresignedNotebookUrl as sensitive, so SDKs and the AWS CLI no longer print the session token in logs or default output.

## __Amazon Aurora DSQL__
  - ### Features
    - Adds support for point-in-time recovery (PITR) in Amazon Aurora DSQL. Create a new cluster from an existing or deleted cluster at a chosen point in time within the configured retention window of 1-35 days.

## __Amazon Elastic Compute Cloud__
  - ### Features
    - Adding new reserved volume parameters

## __Amazon Omics__
  - ### Features
    - Adds the manifestLogStream field to the logLocation returned by GetRun. It names the CloudWatch Logs log stream that holds the run manifest.

## __Amazon OpenSearch Service__
  - ### Features
    - Adds APIs to create, get, list, and cancel ingestion jobs, and to create, get, list, and delete ingestion streams, for ingesting data from Amazon S3 into Amazon OpenSearch Service.

## __Amazon S3 Vectors__
  - ### Features
    - Amazon S3 Vectors now supports server access logging, providing you detailed records of the requests made to your vector buckets.

## __Amazon Simple Email Service__
  - ### Features
    - Fixes the CreateExportJob and ListExportJobs examples, adds a UTC time zone to the StartDate and EndDate values, and corrects the CreatedTimestamp value.

## __Elastic Load Balancing__
  - ### Features
    - This release adds support for QUIC connection ID encryption on Network Load Balancer target groups. When you create a QUIC target group, you can have your targets encrypt the server ID in QUIC connection IDs using keys that Elastic Load Balancing manages in AWS Secrets Manager.

## __Inspector2__
  - ### Features
    - Amazon Inspector adds support for AWS Lambda package and code scanning for Node.js 26.x, and code scanning for Node.js 24.x.

## __Interconnect__
  - ### Features
    - Adds the StartPartnerAvailabilitySearch, GetPartnerAvailabilitySearch, and ListPartnerAvailabilitySearches APIs, which let you find Last Mile partners that offer connectivity at a given address.

## __Netty NIO HTTP Client__
  - ### Bugfixes
    - Fixed an issue where `NettyNioAsyncHttpClient` ignored the datagram channel factory set with `SdkEventLoopGroup.Builder#datagramChannelFactory` when the group was passed to `NettyNioAsyncHttpClient.Builder#eventLoopGroup`. The client used a factory chosen from the event loop group type instead. With this fix, the client uses the configured factory.
    - Fixed handling of connection resets on JDK 13 and later. A reset reported as `Connection reset` instead of `Connection reset by peer` was not recognized as a closed connection, so the request failed without the SDK's closed-connection message. With this fix, these resets fail HTTP/1.1 and HTTP/2 requests with the same `IOException` as `Connection reset by peer`. Custom retry conditions that check only the direct cause for `SocketException` should check the full cause chain.

## __PcaConnectorAd__
  - ### Features
    - AWS Private CA Connector for Active Directory now supports FIPS endpoints in the AWS GovCloud (US-East) and AWS GovCloud (US-West) Regions.

# __2.60.3__ __2026-12-09__
## __AWS CloudFormation__
  - ### Features
    - Adds the PutTypePolicy, GetTypePolicy, and DeleteTypePolicy APIs. An AWS Organizations management account can use them to share a private CloudFormation resource type with accounts and organizational units in its organization.

## __AWS Elemental Inference__
  - ### Features
    - Adds soccer and ice hockey as supported sports for play-by-play event clipping and fixture search. DeleteFeedPolicy can now return ConflictException.

## __AWS IoT SiteWise__
  - ### Features
    - Adds RedrivePipelineExecution to resume a failed Scenario Discovery pipeline execution by re-running only failed compute nodes, DeletePipelineExecutionArtifacts to delete retained artifacts, and artifact retention configuration on pipelines and executions.

## __AWS Lambda__
  - ### Features
    - Adds the CreateLayer, GetLayer, UpdateLayer, and DeleteLayer APIs to manage Lambda layers as resources. You can tag layers and use tags for attribute-based access control (ABAC) on layers and layer versions. ListLayers now supports filtering by layer state.

## __AWS MediaTailor__
  - ### Features
    - AWS Elemental MediaTailor - Channel assembly programs can now optionally emit SCTE-35 program start (0x10) and program end (0x11) markers in HLS and DASH output. Set Scte35Markers with ProgramStartEndMarkers on CreateProgram, UpdateProgram, or an AlternateMedia item to turn the markers on.

## __AWS SDK for Java v2__
  - ### Features
    - Updated endpoint and partition metadata.

## __Agent Registry__
  - ### Features
    - Minor formatting changes, no functional change

## __Agent Registry Control__
  - ### Features
    - Minor formatting changes, no functional difference

## __Amazon Connect Service__
  - ### Features
    - This release updates the UpdateInstanceAttribute, DescribeInstanceAttribute, and ListInstanceAttributes APIs. You can use them to programmatically enable or disable recording of live screen monitoring sessions on the specified Amazon Connect Customer instance.

## __Amazon DataZone__
  - ### Features
    - Adds subscribedLocation (account ID and Region) support for identity-based subscriptions. Adds defaultSubscribedLocation to CreateSubscriptionRequest and subscribedLocation to CreateSubscriptionGrant, and returns them in the subscription, subscription request, and subscription grant APIs.

## __Amazon Elastic Compute Cloud__
  - ### Features
    - Adds support for applying your organization path as a stamp on your EC2 images (AMIs) and configuring organization paths as ImageProviders in Allowed AMIs

## __Amazon Elastic Kubernetes Service__
  - ### Features
    - Adds support for worker node Certificate Authorities (CA) cluster insights.

## __Amazon HealthLake__
  - ### Features
    - Updates documentation for AWS HealthLake backup and restore operations, adds a length constraint to the ProfileName parameter, and adds warnings to the TransformData documentation

## __Amazon Simple Email Service__
  - ### Features
    - Amazon SES now supports message threading for conversational email. Use the new MessageThreading option in TrackingOptions of CreateConfigurationSet and UpdateConfigurationSet to add a unique Reply-To address to your emails and route replies to a Mail Manager rule set.

## __Elastic Load Balancing__
  - ### Features
    - Update documentation for ELB SslPolicies

## __MailManager__
  - ### Features
    - Amazon SES Mail Manager now supports the Reply rule action. Use it in a rule set to send replies that an AWS Lambda function or an Amazon Bedrock AgentCore Harness generates. GetArchiveMessage now also returns the conversation thread of an archived message.

## __Security Incident Response__
  - ### Features
    - Adds additional response fields to GetFindingMetrics API to support more accurate lifecycle metrics.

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

