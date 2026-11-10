const { S3Client, HeadBucketCommand, CreateBucketCommand, HeadObjectCommand,
  CopyObjectCommand, DeleteObjectCommand, PutObjectCommand, GetObjectCommand } = require('@aws-sdk/client-s3');
const { getSignedUrl } = require('@aws-sdk/s3-request-presigner');
const { storage: defaultConfig } = require('../config/environment');

const MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
const ALLOWED_ATTACHMENT_MIME_TYPES = new Set([
  'image/jpeg', 'image/png', 'image/webp', 'image/gif', 'application/pdf',
  'application/msword', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.ms-excel', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', 'text/plain',
]);

function toStagingObjectKey(key) {
  const clean = String(key || '').replace(/^\/+/, '');
  return clean.startsWith('staging/') ? clean : `staging/${clean}`;
}
function toFinalObjectKey(key) {
  return String(key || '').replace(/^\/+/, '').replace(/^staging\//, '');
}
function sanitizeAttachmentFileName(name) {
  return (String(name || 'attachment').replace(/[\r\n"\\<>|:*?]/g, '_').trim() || 'attachment').slice(0, 200);
}
function isAllowedMimeType(type) {
  return ALLOWED_ATTACHMENT_MIME_TYPES.has(String(type || '').trim().toLowerCase());
}
function clientFor(config, publicEndpoint = false) {
  return new S3Client({
    endpoint: publicEndpoint ? (config.publicEndpoint || config.endpoint) : config.endpoint,
    region: config.region,
    forcePathStyle: config.forcePathStyle,
    credentials: { accessKeyId: config.accessKey, secretAccessKey: config.secretKey },
    requestChecksumCalculation: 'WHEN_REQUIRED',
    maxAttempts: 1,
  });
}
function notFound(error) {
  return error?.$metadata?.httpStatusCode === 404 || error?.name === 'NotFound' || error?.name === 'NoSuchKey';
}
let bucketInitialized = false;
const defaultS3Adapter = {
  async ensureBucketExists(config = defaultConfig) {
    if (bucketInitialized) return;
    const client = clientFor(config);
    try {
      await client.send(new HeadBucketCommand({ Bucket: config.bucketName }), { abortSignal: AbortSignal.timeout(4000) });
    } catch (error) {
      if (!notFound(error)) throw error;
      try {
        await client.send(new CreateBucketCommand({ Bucket: config.bucketName,
          ...(config.region !== 'us-east-1' ? { CreateBucketConfiguration: { LocationConstraint: config.region } } : {}),
        }), { abortSignal: AbortSignal.timeout(4000) });
      } catch (createError) {
        if (createError.name !== 'BucketAlreadyOwnedByYou') throw createError;
      }
    }
    bucketInitialized = true;
  },
  async createPresignedPutUrl({ objectKey, mimeType, expiresInSeconds = 300, config = defaultConfig }) {
    const stagingObjectKey = toStagingObjectKey(objectKey);
    const uploadUrl = await getSignedUrl(clientFor(config, true), new PutObjectCommand({
      Bucket: config.bucketName, Key: stagingObjectKey, ContentType: mimeType,
    }), { expiresIn: expiresInSeconds });
    return { uploadUrl, stagingObjectKey, expiresInSeconds };
  },
  async createPresignedGetUrl({ objectKey, fileName, mimeType, expiresInSeconds = 900, config = defaultConfig }) {
    const safeName = sanitizeAttachmentFileName(fileName);
    const isInline = String(mimeType || '').startsWith('image/') || mimeType === 'application/pdf';
    const downloadUrl = await getSignedUrl(clientFor(config, true), new GetObjectCommand({
      Bucket: config.bucketName, Key: toFinalObjectKey(objectKey),
      ResponseContentDisposition: `${isInline ? 'inline' : 'attachment'}; filename="${safeName}"`,
      ...(mimeType ? { ResponseContentType: mimeType } : {}),
    }), { expiresIn: expiresInSeconds });
    return { downloadUrl, expiresInSeconds };
  },
  async headObject(objectKey, config = defaultConfig) {
    try {
      const result = await clientFor(config).send(new HeadObjectCommand({ Bucket: config.bucketName, Key: objectKey }),
        { abortSignal: AbortSignal.timeout(4000) });
      return { exists: true, sizeBytes: result.ContentLength, contentLength: result.ContentLength,
        mimeType: result.ContentType?.split(';')[0].trim().toLowerCase() || null,
        contentType: result.ContentType?.split(';')[0].trim().toLowerCase() || null, etag: result.ETag || null };
    } catch (error) {
      if (notFound(error)) return { exists: false };
      throw error;
    }
  },
  async promoteStagingObject(objectKey, { expectedEtag, expectedSize, expectedMime, config = defaultConfig } = {}) {
    if (!expectedEtag) throw new Error('Storage did not provide an ETag for the uploaded file');
    const finalKey = toFinalObjectKey(objectKey);
    const existing = await this.headObject(finalKey, config);
    if (existing.exists) {
      if (!expectedEtag || existing.etag !== expectedEtag || existing.contentLength !== expectedSize || existing.contentType !== expectedMime) {
        const error = new Error('Existing attachment does not match uploaded file'); error.status = 409; throw error;
      }
      return { finalObjectKey: finalKey };
    }
    const source = `/${config.bucketName}/${toStagingObjectKey(objectKey)}`.split('/').map(encodeURIComponent).join('/');
    await clientFor(config).send(new CopyObjectCommand({ Bucket: config.bucketName, Key: finalKey, CopySource: source,
      ...(expectedEtag ? { CopySourceIfMatch: expectedEtag } : {}),
    }), { abortSignal: AbortSignal.timeout(5000) });
    return { finalObjectKey: finalKey };
  },
  async deleteObject(objectKey, config = defaultConfig) {
    await clientFor(config).send(new DeleteObjectCommand({ Bucket: config.bucketName, Key: objectKey }),
      { abortSignal: AbortSignal.timeout(4000) });
    return true;
  },
};

let activeAdapter = defaultS3Adapter;
function getStorageAdapter() { return activeAdapter; }
function setStorageAdapter(adapter) { activeAdapter = adapter || defaultS3Adapter; }
function resetStorageAdapter() { activeAdapter = defaultS3Adapter; bucketInitialized = false; }

module.exports = { MAX_ATTACHMENT_BYTES, MAX_ATTACHMENT_SIZE_BYTES: MAX_ATTACHMENT_BYTES,
  ALLOWED_ATTACHMENT_MIME_TYPES, isAllowedMimeType, sanitizeAttachmentFileName,
  sanitizeFileName: sanitizeAttachmentFileName, toStagingObjectKey, toFinalObjectKey,
  createPresignedPutUrl: defaultS3Adapter.createPresignedPutUrl,
  createPresignedGetUrl: defaultS3Adapter.createPresignedGetUrl,
  getStorageAdapter, setStorageAdapter, resetStorageAdapter };
