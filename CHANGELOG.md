 #### 👋 _Looking for changelogs for older versions? You can find them in the [changelogs](./changelogs) directory._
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

