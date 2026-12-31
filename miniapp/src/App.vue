<script>
import { extractOrderNo } from './utils/scan'
import { rememberOrder, resumeOrder } from './utils/flow'
import { requireLogin, isLoggedIn } from './utils/auth'

// A cold link directly to the order page is already handled by that page's onLoad/onShow.
let initialOrderPage = ''

export default {
  onLaunch(options) {
    const query = options?.query || {}
    const orderNo = extractOrderNo(query,true)
    if (orderNo) rememberOrder(orderNo)
    initialOrderPage = /^\/?pages\/flow\/order(?:\?|$)/.test(options?.path || '') ? orderNo : ''
    requireLogin()
  },
  onShow(options) {
    const query = options?.query || {}
    const orderNo = extractOrderNo(query,true)
    const alreadyOpening = initialOrderPage === orderNo
    initialOrderPage = ''
    if (!orderNo || alreadyOpening) return
    rememberOrder(orderNo)
    // Wait until the initial page exists. The login page may already consume
    // this destination; never redirect it back home or replay a stale entry.
    setTimeout(() => {
      if (isLoggedIn() && uni.getStorageSync('forgeflow-mini-return-order') === orderNo) {
        resumeOrder()
      }
    }, 0)
  },
}
</script>

<style>
page {
  min-height: 100%;
  background: #f3f6fa;
  color: #172033;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC",
    "Hiragino Sans GB", "Microsoft YaHei", sans-serif;
  font-size: 28rpx;
}

view,
text,
input,
textarea,
button,
image {
  box-sizing: border-box;
}

button {
  margin: 0;
  border-radius: 12rpx;
  font-size: 28rpx;
  line-height: 1;
}

button::after {
  border: 0;
}

.page-shell {
  min-height: 100vh;
  padding: 28rpx 28rpx calc(48rpx + env(safe-area-inset-bottom));
}

.surface {
  background: #ffffff;
  border: 1rpx solid #e3e9f1;
  border-radius: 20rpx;
  box-shadow: 0 10rpx 30rpx rgba(27, 50, 84, 0.055);
}

.section-title {
  color: #172033;
  font-size: 31rpx;
  font-weight: 700;
  line-height: 1.35;
}

.section-caption {
  margin-top: 8rpx;
  color: #697386;
  font-size: 24rpx;
  line-height: 1.5;
}

.primary-button,
.secondary-button,
.danger-button {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 92rpx;
  padding: 0 32rpx;
  font-weight: 650;
}

.primary-button {
  background: linear-gradient(135deg, #245fc5 0%, #2f7ce6 100%);
  color: #ffffff;
  box-shadow: 0 8rpx 20rpx rgba(37, 99, 235, 0.2);
}

.primary-button[disabled] {
  background: #9eb9f3;
  color: #ffffff;
  box-shadow: none;
}

.action-reason {
  display: block;
  min-width: 0;
  margin-top: 8rpx;
  color: #b42318;
  font-size: 24rpx;
  line-height: 1.5;
  white-space: normal;
  overflow-wrap: anywhere;
}

.secondary-button {
  border: 1rpx solid #cdd7e5;
  background: #f9fbfe;
  color: #25324a;
}

.danger-button {
  border: 1rpx solid #fecaca;
  background: #ffffff;
  color: #c12e2e;
}

.field-label {
  display: block;
  margin-bottom: 14rpx;
  color: #39445a;
  font-size: 26rpx;
  font-weight: 650;
}

.field-control {
  width: 100%;
  min-height: 88rpx;
  padding: 0 24rpx;
  border: 1rpx solid #cfd8e6;
  border-radius: 12rpx;
  background: #fbfcfe;
  color: #172033;
  font-size: 28rpx;
}

.field-control:focus {
  border-color: #2563eb;
}

.status-tag {
  display: inline-flex;
  align-items: center;
  min-height: 40rpx;
  padding: 0 14rpx;
  border-radius: 999rpx;
  font-size: 22rpx;
  font-weight: 600;
}

.status-finished {
  background: #e8f7ed;
  color: #18783a;
}

.status-progress {
  background: #fff4d8;
  color: #946200;
}

.status-rework {
  background: #feeceb;
  color: #bd2d2d;
}

.status-confirmed {
  background: #e9f0ff;
  color: #1d57c8;
}

.status-neutral {
  background: #edf0f4;
  color: #596377;
}

.empty-state {
  padding: 72rpx 24rpx;
  color: #8b95a7;
  font-size: 24rpx;
  line-height: 1.6;
  text-align: center;
}
</style>
