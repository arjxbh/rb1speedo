'use strict';
// Run once from an authorized operator workstation after upgrading the writer.
// Never grant the shared host Scan. No footage, credentials or emails are read.
const { DynamoDBClient } = require('@aws-sdk/client-dynamodb');
const { DynamoDBDocumentClient, ScanCommand } = require('@aws-sdk/lib-dynamodb');
const { database } = require('../server/aws.cjs');
const { member, uuid, downloadable, linkKey, videoKey, videoRow } = require('../server/library.cjs');

async function indexMemberClips(db, scanDevices, apply) {
  const counts = { devices: 0, videos: 0, created: 0 };
  async function insert(k, data) {
    if (!apply) return;
    try { await db.create(k, data); counts.created++; }
    catch (error) { if (error.name !== 'ConditionalCheckFailedException') throw error; }
  }
  let cursor;
  do {
    const devices = await scanDevices(cursor);
    for (const d of devices.Items) {
      if (!member.test(d.memberId) || !uuid.test(d.id) || d.pk !== 'DEVICE#' + d.id || d.revoked !== false) continue;
      counts.devices++;
      await insert(linkKey(d.memberId, d.id), {});
      let start;
      do {
        const page = await db.page(d.pk, 'CLIP#', start, true, 100);
        for (const c of page.items) {
          if (c.sk !== 'CLIP#' + c.id || !downloadable(c, d.id, c.id, Math.floor(Date.now() / 1000))) continue;
          counts.videos++;
          await insert(videoKey(c), videoRow(c));
        }
        start = page.cursor;
      } while (start);
    }
    cursor = devices.LastEvaluatedKey;
  } while (cursor);
  return counts;
}
if (require.main === module) {
  const { RB1_TABLE, AWS_REGION = 'us-east-1' } = process.env;
  if (!RB1_TABLE || RB1_TABLE === 'None' || process.argv.length > 3 || (process.argv[2] && process.argv[2] !== '--apply'))
    throw new Error('Set RB1_TABLE and run with no arguments for counts, or --apply to add missing index rows');
  const client = DynamoDBDocumentClient.from(new DynamoDBClient({ region: AWS_REGION }));
  const scan = ExclusiveStartKey => client.send(new ScanCommand({
    TableName: RB1_TABLE, ExclusiveStartKey, ConsistentRead: true,
    FilterExpression: 'begins_with(pk, :device) AND sk = :meta AND attribute_exists(memberId)',
    ExpressionAttributeValues: { ':device': 'DEVICE#', ':meta': 'META' },
    ExpressionAttributeNames: { '#id': 'id', '#revoked': 'revoked' },
    ProjectionExpression: 'pk, #id, memberId, #revoked'
  }));
  indexMemberClips(database(RB1_TABLE, AWS_REGION), scan, process.argv[2] === '--apply')
    .then(console.log).catch(error => { console.error('Indexing failed:', error.name); process.exitCode = 1; });
}
module.exports = { indexMemberClips };
