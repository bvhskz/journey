<script setup lang="ts">
withDefaults(defineProps<{ compact?: boolean }>(), { compact: false })
</script>

<template>
  <router-link
    to="/workspace/step1"
    class="brand"
    :class="{ 'brand-compact': compact }"
    aria-label="行程助手，返回行程输入"
  >
    <span class="brand-mark" aria-hidden="true">
      <svg viewBox="0 0 40 40" fill="none">
        <circle cx="11.5" cy="27.5" r="3.2" stroke="currentColor" stroke-width="2.1" />
        <circle cx="29" cy="12.5" r="3.2" stroke="currentColor" stroke-width="2.1" />
        <path
          d="M14.2 25.6c3.8-1.3 2.3-6.3 6.1-7.8 2.7-1 4.9.4 5.5 2.2.8 2.5-2 5.5-4.1 5.9"
          stroke="currentColor"
          stroke-width="2.1"
          stroke-linecap="round"
        />
        <path d="M27.3 19.8l1.9-2.8 1.3 3.1" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </span>
    <span v-if="!compact" class="brand-copy">
      <strong>行程助手</strong>
      <span class="brand-sub">JOURNEY PLANNER</span>
    </span>
  </router-link>
</template>

<style scoped>
.brand {
  display: inline-flex;
  align-items: center;
  gap: 11px;
  min-width: 0;
  color: var(--ink-900);
  text-decoration: none;
}

.brand-mark {
  display: grid;
  width: 40px;
  height: 40px;
  flex: 0 0 40px;
  color: #fff;
  background: linear-gradient(145deg, var(--brand-500), var(--brand-700));
  border: 1px solid rgba(255, 255, 255, 0.28);
  border-radius: 13px;
  box-shadow: 0 8px 18px rgba(20, 86, 73, 0.22), inset 0 1px 0 rgba(255, 255, 255, 0.22);
  place-items: center;
}

.brand-mark svg {
  width: 29px;
  height: 29px;
}

.brand-copy {
  display: flex;
  flex-direction: column;
  line-height: 1;
  white-space: nowrap;
}

.brand-copy strong {
  font-size: 18px;
  font-weight: 800;
  letter-spacing: 0.02em;
}

.brand-sub {
  margin-top: 6px;
  color: var(--ink-400);
  font-size: 8.5px;
  font-weight: 750;
  letter-spacing: 0.18em;
}

.brand:hover .brand-mark {
  transform: translateY(-1px) rotate(-2deg);
  box-shadow: 0 11px 22px rgba(20, 86, 73, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.22);
}

.brand-mark {
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}

.brand-compact .brand-mark {
  width: 36px;
  height: 36px;
  flex-basis: 36px;
}

.brand-compact .brand-mark svg {
  width: 26px;
  height: 26px;
}

@media (max-width: 560px) {
  .brand {
    gap: 8px;
  }

  .brand-mark {
    width: 36px;
    height: 36px;
    flex-basis: 36px;
    border-radius: 11px;
  }

  .brand-mark svg {
    width: 26px;
    height: 26px;
  }

  .brand-copy strong {
    font-size: 16px;
  }

  .brand-sub {
    display: none;
  }
}
</style>
