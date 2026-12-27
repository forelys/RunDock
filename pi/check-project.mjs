import {summarize} from './summarize.mjs'
const result = summarize(process.argv[2])
if (result.exercise !== 'ORDER_PROJECT' || !result.verifiedRepair) process.exitCode = 1
