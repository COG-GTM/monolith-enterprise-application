const { http } = require('@google-cloud/functions-framework');
const { runSyntheticHandler } = require('@google-cloud/synthetics-sdk-api');
const { signedInRead } = require('./read');

http('snowmanIapRead', runSyntheticHandler(async () => {
  await signedInRead(process.env.IAP_READ_URL, process.env.IAP_AUDIENCE, process.env.IAP_LB_IP);
}));
