<script setup lang="ts">
import { createAccount, listAccounts, resetPassword, setAccountEnabled } from '../../api/accounts'
import AccountsPanel from '../../ui/AccountsPanel.vue'

// 原型 pageAccounts：磅秤员账号。列表、新增、重置密码、停用与只显示一次的密码见 AccountsPanel（平台管公司管理员也用它）
const api = { list: listAccounts, create: createAccount, reset: resetPassword, setEnabled: setAccountEnabled }
</script>

<template>
  <AccountsPanel noun="磅秤员" signed-in="APP" :api="api">
    <template #head="{ add }">
      <div class="top">
        <div><h1>磅秤员账号</h1></div>
        <div class="acts"><button class="btn dark" @click="add">新增磅秤员</button></div>
      </div>
    </template>
  </AccountsPanel>
</template>
