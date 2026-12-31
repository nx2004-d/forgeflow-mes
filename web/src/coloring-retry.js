import sha256 from 'js-sha256'

// 上色作业写入的重试键。
//
// 每次写入都会带上操作编号(operationId)，这样断网后重试不会产生第二条记录。
// 键里必须区分同一路径下的不同目标：否则两条内容相同长度的不同反馈会共用
// 一个操作编号，第二条会被服务端当成重放丢弃。
//
// 目标内容用 SHA-256 摘要参与计算，键的长度固定，也不会把反馈正文写进
// sessionStorage。
export function coloringRetryKey({ userId, jobId, path, scope = '' }) {
  const target = scope === '' || scope === null || scope === undefined
    ? ''
    : ':' + sha256.create().update(String(scope)).hex()
  return 'coloring-v2:' + userId + ':' + jobId + ':' + path + target
}
