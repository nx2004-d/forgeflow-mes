

/**
 * 全局配置文件
 */
export default {
  reportUrl: 'http://localhost:8080/ureport',
  print_transfer_url: process.env.VUE_APP_PRINT_TRANSFER_URL || 'http://127.0.0.1:17522',
  print_transfer_token: '',
}
