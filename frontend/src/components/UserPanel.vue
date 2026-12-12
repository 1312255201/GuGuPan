<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { Plus, Users, KeyRound, Search, RefreshCw } from "lucide-vue-next";
import { api, bytes, date, message, toast } from "../api";
import Modal from "./Modal.vue";
interface Member {
  username: string;
  enabled: boolean;
  createdAt: number;
  fileCount: number;
  usedBytes: number;
}
const accounts = ref<Member[]>([]);
const search = ref("");
const busy = ref(false);
const loading = ref(true);
const error = ref("");
const dialog = ref<"create" | "reset" | "toggle" | "">("");
const target = ref<Member>();
const username = ref("");
const password = ref("");
const confirmation = ref("");
const filtered = computed(() =>
  accounts.value.filter((m) =>
    m.username.toLowerCase().includes(search.value.trim().toLowerCase()),
  ),
);
async function load() {
  loading.value = true;
  error.value = "";
  try {
    accounts.value = await api<Member[]>("/admin/users");
  } catch (failure) {
    error.value = message(failure);
  } finally {
    loading.value = false;
  }
}
onMounted(load);
function close() {
  dialog.value = "";
  password.value = "";
  confirmation.value = "";
  error.value = "";
}
function open(action: "create" | "reset" | "toggle", member?: Member) {
  close();
  username.value = member?.username ?? "";
  target.value = member;
  dialog.value = action;
}
const heading = computed(() => {
  if (dialog.value === "create") return "新建用户";
  if (dialog.value === "reset") return "重置密码";
  return target.value?.enabled ? "停用账号" : "启用账号";
});
async function save() {
  if (busy.value) return;
  error.value = "";
  if (dialog.value !== "toggle" && password.value !== confirmation.value) {
    error.value = "两次输入的密码不一致";
    return;
  }
  busy.value = true;
  try {
    if (dialog.value === "create") {
      await api("/admin/users", "POST", {
        username: username.value,
        password: password.value,
      });
    } else if (target.value) {
      const body =
        dialog.value === "toggle"
          ? { enabled: !target.value.enabled }
          : { password: password.value };
      await api(
        "/admin/users/" + encodeURIComponent(target.value.username),
        "PATCH",
        body,
      );
    }
    toast(heading.value + "成功");
    close();
    search.value = "";
    await load();
  } catch (failure) {
    error.value = message(failure);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <div class="links-toolbar member-toolbar">
    <div class="search-box">
      <Search :size="17" /><input
        v-model="search"
        placeholder="搜索账号"
        aria-label="搜索账号"
      />
    </div>
    <button class="button primary" @click="open('create')">
      <Plus :size="17" />新建用户
    </button>
  </div>
  <div v-if="error && !dialog" class="error-banner" role="alert">
    {{ error
    }}<button class="text-button" @click="load">
      <RefreshCw :size="16" />重试
    </button>
  </div>
  <p v-else-if="loading" class="loading-state">正在加载用户…</p>
  <div v-else-if="filtered.length" class="links-grid">
    <article
      class="link-card"
      v-for="member in filtered"
      :key="member.username"
    >
      <div class="link-card-top">
        <span class="avatar">{{
          member.username.slice(0, 1).toUpperCase()
        }}</span>
        <span class="state-pill" :class="{ inactive: !member.enabled }">{{
          member.enabled ? "使用中" : "已停用"
        }}</span>
      </div>
      <h2>{{ member.username }}</h2>
      <p class="link-note">
        {{ member.fileCount }} 个文件 · 已用 {{ bytes(member.usedBytes) }}
      </p>
      <div class="link-meta">创建于 {{ date(member.createdAt) }}</div>
      <div class="link-card-footer">
        <button class="text-button" @click="open('reset', member)">
          <KeyRound :size="15" />重置密码
        </button>
        <button class="text-button" @click="open('toggle', member)">
          {{ member.enabled ? "停用账号" : "启用账号" }}
        </button>
      </div>
    </article>
  </div>
  <div v-else class="empty-state empty-panel">
    <Users :size="36" />
    <h3>{{ search ? "没有匹配的账号" : "还没有普通用户" }}</h3>
    <p v-if="!search">创建账号后，用户可以登录并分享自己的文件。</p>
  </div>
  <Modal v-if="dialog" :title="heading" @close="!busy && close()">
    <form class="form-stack" @submit.prevent="save">
      <label v-if="dialog === 'create'"
        >账号<input
          v-model.trim="username"
          minlength="2"
          maxlength="32"
          required
          autocomplete="off"
          placeholder="2～32 位，中文、字母、数字或下划线等"
      /></label>
      <strong v-else>{{ username }}</strong>
      <template v-if="dialog !== 'toggle'">
        <label
          >{{ dialog === "create" ? "初始密码" : "新密码"
          }}<input
            v-model="password"
            required
            type="password"
            autocomplete="new-password"
            minlength="10"
            maxlength="64"
            placeholder="至少 10 个字符"
        /></label>
        <label
          >确认密码<input
            v-model="confirmation"
            required
            type="password"
            autocomplete="new-password"
            minlength="10"
            maxlength="64"
        /></label>
        <p class="form-help">
          {{
            dialog === "create"
              ? "用户可以管理自己的文件与分享，使用全站共享容量。"
              : "重置后，此用户在各设备上都需要重新登录。"
          }}
        </p>
      </template>
      <p v-else>
        {{
          target?.enabled
            ? "停用后，该用户会退出登录，已发出的分享链接也会暂停访问。文件仍按原期限保留。"
            : "启用后，用户可以重新登录，仍有效的分享链接将恢复访问。"
        }}
      </p>
      <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
      <button class="button primary wide" :disabled="busy">
        {{ heading }}
      </button>
    </form>
  </Modal>
</template>
<style scoped>
.member-toolbar {
  flex-wrap: wrap;
  gap: 12px;
}
.member-toolbar .search-box {
  min-width: 0;
  flex: 1;
  max-width: 330px;
}
.link-card h2 {
  overflow-wrap: anywhere;
}
</style>
