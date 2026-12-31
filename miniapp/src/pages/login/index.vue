<template>
  <view class="login-page">
    <view class="safe-top"></view>

    <view class="brand-block">
      <image class="brand-wordmark" src="/static/forgeflow-wordmark.png" mode="aspectFit" />
      <text class="brand-product">MES 生产进度</text>
    </view>

    <view class="login-panel surface">
      <template v-if="bindingRequired">
        <view class="panel-heading">绑定员工账号</view>
        <view class="panel-subtitle">请输入管理员为你生成的一次性绑定码</view>

        <view class="form-group">
          <text class="field-label">绑定码</text>
          <input
            v-model="bindCode"
            class="field-control bind-code-input"
            maxlength="9"
            placeholder="XXXX-XXXX"
            confirm-type="done"
            @input="normalizeBindCode"
            @confirm="bindAccount"
          />
        </view>

        <button
          class="primary-button full-button"
          :disabled="!!bindReason"
          :loading="submitting"
          @tap="bindAccount"
        >
          确认绑定
        </button>
        <text v-if="bindReason" class="action-reason">{{ bindReason }}</text>
        <button class="text-button" @tap="resetWechatLogin">重新获取微信登录状态</button>
      </template>

      <template v-else-if="passwordMode">
        <view class="panel-heading">员工账号登录</view>
        <view class="form-group">
          <text class="field-label">账号</text>
          <input
            v-model.trim="passwordForm.username"
            class="field-control"
            placeholder="请输入员工账号"
            confirm-type="next"
          />
        </view>
        <view class="form-group">
          <text class="field-label">密码</text>
          <input
            v-model="passwordForm.password"
            class="field-control"
            password
            placeholder="请输入密码"
            confirm-type="done"
            @confirm="passwordLogin"
          />
        </view>
        <button
          class="primary-button full-button"
          :disabled="!!passwordReason"
          :loading="submitting"
          @tap="passwordLogin"
        >
          登录
        </button>
        <text v-if="passwordReason" class="action-reason">{{ passwordReason }}</text>
        <button class="text-button" @tap="passwordMode = false">返回微信登录</button>
      </template>

      <template v-else>
        <view class="panel-heading">员工登录</view>
        <button
          class="wechat-button full-button"
          :disabled="submitting"
          :loading="submitting"
          @tap="wechatLogin"
        >
          微信一键登录
        </button>
        <text v-if="submitting" class="action-reason">正在验证微信身份，请等待登录结果。</text>
        <button class="account-button full-button" @tap="passwordMode = true">
          使用员工账号登录
        </button>
      </template>
    </view>

    <view class="login-footer">FORGEFLOW MES</view>
  </view>
</template>

<script>
import { isLoggedIn, saveSession } from '../../utils/auth'
import { resumeOrder } from '../../utils/flow'
import { post } from '../../utils/request'

export default {
  data() {
    return {
      submitting: false,
      bindingRequired: false,
      passwordMode: false,
      sessionTicket: '',
      bindCode: '',
      passwordForm: {
        username: '',
        password: '',
      },
    }
  },
  computed: {
    bindReason() {
      if (this.submitting) return '正在绑定账号，请等待绑定结果。'
      if (!this.sessionTicket) return '缺少微信登录凭证，请点下方“重新获取微信登录状态”。'
      const remaining = 8 - this.bindCode.replace(/-/g, '').length
      return remaining > 0 ? `绑定码还差 ${remaining} 位，请补齐管理员提供的 8 位绑定码。` : ''
    },
    passwordReason() {
      if (this.submitting) return '正在验证身份，请等待登录结果。'
      const { username, password } = this.passwordForm
      if (!username && !password) return '账号和密码未填写，请先输入员工账号和密码。'
      if (!username) return '缺少员工账号，请输入账号。'
      return password ? '' : '缺少密码，请输入密码。'
    },
  },
  onLoad() {
    if (isLoggedIn()) {
      resumeOrder()
    }
  },
  methods: {
    async wechatLogin() {
      if (this.submitting) return
      this.submitting = true
      try {
        const loginResult = await new Promise((resolve, reject) => {
          uni.login({
            provider: 'weixin',
            success: resolve,
            fail: reject,
          })
        })
        if (!loginResult.code) throw new Error('没有获取到微信登录凭证')

        const response = await post(
          '/badge/mini/auth/login',
          { code: loginResult.code },
          { auth: false }
        )
        if (response.data && response.data.needBinding) {
          this.sessionTicket = response.data.sessionTicket
          this.bindingRequired = true
          return
        }
        this.completeLogin(response.data)
      } catch (error) {
        this.showError(error)
      } finally {
        this.submitting = false
      }
    },
    normalizeBindCode(event) {
      const raw = String(event.detail.value || '')
        .toUpperCase()
        .replace(/[^2-9A-HJ-NP-Z]/g, '')
        .slice(0, 8)
      this.bindCode = raw.length > 4 ? `${raw.slice(0, 4)}-${raw.slice(4)}` : raw
    },
    async bindAccount() {
      if (this.submitting || !this.sessionTicket) return
      const code = this.bindCode.replace(/-/g, '')
      if (code.length !== 8) {
        uni.showToast({ title: '请输入完整绑定码', icon: 'none' })
        return
      }

      this.submitting = true
      try {
        const response = await post(
          '/badge/mini/auth/bind',
          { sessionTicket: this.sessionTicket, bindCode: this.bindCode },
          { auth: false }
        )
        this.completeLogin(response.data)
      } catch (error) {
        this.showError(error)
      } finally {
        this.submitting = false
      }
    },
    async passwordLogin() {
      if (this.submitting || !this.passwordForm.username || !this.passwordForm.password) return
      this.submitting = true
      try {
        const response = await post(
          '/badge/mini/auth/password',
          this.passwordForm,
          { auth: false }
        )
        this.completeLogin(response.data)
      } catch (error) {
        this.showError(error)
      } finally {
        this.submitting = false
      }
    },
    completeLogin(data) {
      saveSession(data)
      uni.showToast({ title: '登录成功', icon: 'success' })
      setTimeout(() => {
        resumeOrder()
      }, 350)
    },
    resetWechatLogin() {
      this.bindingRequired = false
      this.sessionTicket = ''
      this.bindCode = ''
    },
    showError(error) {
      uni.showModal({
        title: '登录失败',
        content: error.message || '请稍后重试',
        showCancel: false,
      })
    },
  },
}
</script>

<style scoped>
.login-page {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  padding: 0 40rpx calc(40rpx + env(safe-area-inset-bottom));
  background: linear-gradient(180deg, #eaf2ff 0%, #f3f6fa 38%, #f3f6fa 100%);
}

.safe-top {
  height: calc(68rpx + env(safe-area-inset-top));
}

.brand-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin: 26rpx 0 42rpx;
}

.brand-wordmark {
  width: 250rpx;
  height: 104rpx;
}

.brand-product {
  margin-top: 10rpx;
  color: #25324a;
  font-size: 29rpx;
  font-weight: 650;
  line-height: 1.4;
}

.login-panel {
  width: 100%;
  padding: 40rpx 36rpx 26rpx;
  border-color: #dbe5f2;
  box-shadow: 0 18rpx 46rpx rgba(27, 50, 84, 0.1);
}

.panel-heading {
  margin-bottom: 34rpx;
  color: #172033;
  font-size: 36rpx;
  font-weight: 700;
  line-height: 1.35;
  text-align: center;
}

.panel-subtitle {
  margin: -20rpx 0 34rpx;
  color: #697386;
  font-size: 24rpx;
  line-height: 1.5;
  text-align: center;
}

.form-group {
  margin-bottom: 26rpx;
}

.bind-code-input {
  font-size: 36rpx;
  font-weight: 650;
  letter-spacing: 0;
  text-align: center;
}

.full-button {
  width: 100%;
}

.wechat-button {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 92rpx;
  border-radius: 12rpx;
  background: #16794e;
  color: #ffffff;
  font-weight: 650;
  box-shadow: 0 8rpx 20rpx rgba(22, 121, 78, 0.18);
}

.wechat-button[disabled] {
  background: #8bb9a5;
  color: #ffffff;
  box-shadow: none;
}

.account-button {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 92rpx;
  margin-top: 20rpx;
  border: 1rpx solid #cdd7e5;
  border-radius: 12rpx;
  background: #f9fbfe;
  color: #25324a;
  font-weight: 650;
}

.text-button {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 88rpx;
  margin: 10rpx auto 0;
  padding: 0 24rpx;
  background: transparent;
  color: #2563eb;
  font-size: 25rpx;
  font-weight: 600;
}

.login-footer {
  margin-top: auto;
  padding-top: 46rpx;
  color: #697386;
  font-size: 22rpx;
  font-weight: 600;
  letter-spacing: 1rpx;
  text-align: center;
}

@media screen and (max-width: 360px) {
  .login-page {
    padding-right: 28rpx;
    padding-left: 28rpx;
  }

  .login-panel {
    padding-right: 28rpx;
    padding-left: 28rpx;
  }
}

@media screen and (max-height: 700px) {
  .safe-top {
    height: calc(36rpx + env(safe-area-inset-top));
  }

  .brand-block {
    margin-top: 12rpx;
    margin-bottom: 26rpx;
  }

  .brand-wordmark {
    width: 220rpx;
    height: 88rpx;
  }

  .login-panel {
    padding-top: 32rpx;
  }

  .login-footer {
    padding-top: 28rpx;
  }
}
</style>
