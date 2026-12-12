<script setup lang="ts">
import { ref } from "vue";
import Modal from "./Modal.vue";
import UploadBox from "./UploadBox.vue";
import { api, message, type LinkItem } from "../api";

defineProps<{ maxBytes: number }>();
const emit = defineEmits<{
  close: [];
  created: [link: LinkItem, password: string];
}>();
const password = ref("");
const days = ref(3);
const started = ref(false);
const saving = ref(false);
const error = ref("");
const ids = ref<string[]>([]);
const title = ref("");
const batchId = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) =>
  b.toString(16).padStart(2, "0"),
)
  .join("")
  .replace(/^(........)(....)(....)(....)(............)$/, "$1-$2-$3-$4-$5");

async function publish() {
  if (saving.value || !ids.value.length) return;
  saving.value = true;
  error.value = "";
  try {
    const link = await api<LinkItem>(
      "/workspace/shares",
      "POST",
      {
        title: title.value,
        fileIds: ids.value,
        password: password.value,
        days: days.value,
      },
      { "Idempotency-Key": batchId },
    );
    emit("created", link, password.value);
  } catch (failure) {
    error.value = message(failure);
  } finally {
    saving.value = false;
  }
}
function ready(files: string[], name: string) {
  ids.value = files;
  title.value =
    name.slice(0, 100) +
    (files.length > 1 ? " 等 " + files.length + " 个文件" : "");
  void publish();
}
function close() {
  if (
    !saving.value &&
    (!started.value ||
      window.confirm("结束本次快速发送？已传完的文件可在我的文件中找到。"))
  )
    emit("close");
}
</script>
<template>
  <Modal title="快速发送" @close="close">
    <div class="form-stack">
      <div class="form-row">
        <label
          >分享有效期<select v-model.number="days" :disabled="started">
            <option v-for="d in [1, 3, 7, 30]" :key="d" :value="d">
              {{ d }} 天
            </option>
          </select></label
        >
        <label
          >访问密码<input
            v-model="password"
            :disabled="started && !error"
            maxlength="64"
            placeholder="选填，至少 4 个字符"
        /></label>
      </div>
      <p v-if="password.length > 0 && password.length < 4" class="inline-error">
        访问密码至少 4 个字符
      </p>
      <UploadBox
        single-batch
        endpoint="/workspace/files"
        :max-bytes="maxBytes"
        :days="days"
        :disabled="password.length > 0 && password.length < 4"
        @batch-started="started = true"
        @batch-ready="ready"
      />
      <p class="form-help">
        一次选择最多 100 个文件，整批上传成功后自动生成一个分享链接。
      </p>
      <p v-if="saving">正在创建分享…</p>
      <template v-if="error"
        ><p class="inline-error" role="alert">{{ error }}</p>
        <button class="button secondary" @click="publish">
          重试生成分享
        </button></template
      >
    </div>
  </Modal>
</template>
