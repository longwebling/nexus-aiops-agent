<template>
  <svg
    xmlns="http://www.w3.org/2000/svg"
    :width="size"
    :height="size"
    viewBox="0 0 64 64"
    fill="none"
    aria-hidden="true"
  >
    <path
      fill="currentColor"
      fill-rule="evenodd"
      clip-rule="evenodd"
      d="M15.0 16.0C7.2 23.0 6.2 38.0 14.2 48.0C20.2 55.2 31.2 58.2 43.2 56.0C47.0 55.0 49.0 52.0 47.8 48.0C45.8 42.0 44.2 37.0 45.2 32.0C50.2 30.0 55.0 27.6 58.0 24.6C54.0 22.4 49.6 21.0 46.0 19.6L47.0 9.0C43.0 11.6 40.0 14.6 38.5 17.6C36.8 17.2 35.2 17.4 33.8 18.0L30.0 9.5C28.4 13.6 28.2 17.6 29.0 21.6C24.4 26.2 22.4 33.2 25.0 40.0C27.0 45.0 31.8 47.6 35.8 47.6C26.0 48.2 19.6 43.2 18.0 35.2C16.6 28.0 18.6 21.0 15.0 16.0ZM41.2 24.6C42.8 22.2 46.2 22.2 47.8 24.2C45.8 26.0 42.8 26.0 41.2 24.6Z"
    />
  </svg>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    size?: number | string
  }>(),
  {
    size: 20
  }
)
</script>
