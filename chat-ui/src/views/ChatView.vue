<template>
  <div class="flex h-full">
    <ChatSidebar />
    <main class="flex-1 flex flex-col min-w-0">
      <ChatHeader />
      <ChatMessages />
      <ChatInput />
    </main>
  </div>
</template>

<script setup>
import ChatSidebar from '../components/ChatSidebar.vue'
import ChatHeader from '../components/ChatHeader.vue'
import ChatMessages from '../components/ChatMessages.vue'
import ChatInput from '../components/ChatInput.vue'
</script>