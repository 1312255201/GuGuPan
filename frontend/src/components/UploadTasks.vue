<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount } from "vue";
import { api, bytes, date, message, type Stats } from "../api";
defineProps<{ stats: Stats; names: Map<string, string> }>();
const emit = defineEmits<{ changed: [] }>();
interface Task {
  id: string;
  name: string;
  inboxToken: string | null;
  ownerName: string;
  size: number;
  uploadedBytes: number;
  expiresAt: number;
}
const tasks = ref<Task[]>([]);
const error = ref("");
let revision = 0;
let timer: ReturnType<typeof setInterval>;
async function refresh() {
  const request = ++revision;
  try {
    const result = await api<Task[]>("/admin/upload-tasks");
    if (request === revision) {
      tasks.value = result;
      error.value = "";
    }
  } catch (failure) {
    if (request === revision) error.value = message(failure);
  }
}
async function cancel(task: Task) {
  if (!window.confirm("取消“" + task.name + "”并清除已传分片？")) return;
  try {
    await api("/admin/upload-tasks/" + task.id, "DELETE");
    emit("changed");
    await refresh();
  } catch (failure) {
    error.value = message(failure);
  }
}
onMounted(() => {
  void refresh();
  timer = setInterval(() => {
    if (!document.hidden) void refresh();
  }, 15000);
});
onBeforeUnmount(() => clearInterval(timer));
</script>
<template>
  <section class="settings-card">
    <h2>上传任务</h2>
    <p>
      已用 {{ bytes(stats.usedBytes) }} · 上传预留
      {{ bytes(stats.reservedBytes) }} · 剩余
      {{
        bytes(
          Math.max(
            0,
            stats.settings.quotaBytes - stats.usedBytes - stats.reservedBytes,
          ),
        )
      }}
    </p>
    <p v-if="error" role="alert" class="inline-error">{{ error }}</p>
    <div v-for="task in tasks" :key="task.id" class="public-file-row">
      <div>
        <strong>{{ task.name }}</strong
        ><small
          >{{
            task.inboxToken
              ? names.get(task.inboxToken) || "收件箱"
              : task.ownerName || "我的上传"
          }}
          · 已传 {{ bytes(task.uploadedBytes) }} / {{ bytes(task.size) }} ·
          {{ date(task.expiresAt) }} 到期</small
        >
      </div>
      <button class="text-button" @click="cancel(task)">取消任务</button>
    </div>
    <p v-if="!error && !tasks.length" class="form-help">
      当前没有未完成的分片任务
    </p>
  </section>
</template>
