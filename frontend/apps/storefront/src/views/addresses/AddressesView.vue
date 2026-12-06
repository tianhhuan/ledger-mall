<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { CheckCircle2, MapPin, Pencil, Plus, Star, Trash2 } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  Select,
  Skeleton,
  toast,
} from '@ledgermall/ui'
import type { MemberAddressView, RegionNodeView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const api = getStorefrontApi()

const loading = ref(true)
const errorMessage = ref('')
const addresses = shallowRef<MemberAddressView[]>([])
const maxLimit = ref(20)
const regionTree = shallowRef<RegionNodeView[]>([])

const dialogOpen = ref(false)
const editingId = ref<string | null>(null)
const formError = ref('')

const form = reactive({
  receiverName: '',
  receiverMobile: '',
  provinceId: '',
  cityId: '',
  districtId: '',
  detailAddress: '',
  postalCode: '',
  addressLabel: '',
  isDefault: false,
})

const provinceOptions = computed(() =>
  regionTree.value.map((p) => ({ label: p.name, value: p.id })),
)

const selectedProvince = computed(() =>
  regionTree.value.find((p) => p.id === form.provinceId) ?? null,
)

const cityOptions = computed(() =>
  (selectedProvince.value?.children ?? []).map((c) => ({ label: c.name, value: c.id })),
)

const selectedCity = computed(() =>
  (selectedProvince.value?.children ?? []).find((c) => c.id === form.cityId) ?? null,
)

const districtOptions = computed(() =>
  (selectedCity.value?.children ?? []).map((d) => ({ label: d.name, value: d.id })),
)

function onProvinceChange(val: string | number) {
  const nextProv = String(val)
  form.provinceId = nextProv
  const prov = regionTree.value.find((p) => p.id === nextProv)
  const firstCity = prov?.children?.[0]
  form.cityId = firstCity?.id ?? ''
  form.districtId = firstCity?.children?.[0]?.id ?? ''
}

function onCityChange(val: string | number) {
  const nextCity = String(val)
  form.cityId = nextCity
  const city = (selectedProvince.value?.children ?? []).find((c) => c.id === nextCity)
  form.districtId = city?.children?.[0]?.id ?? ''
}

function resetFormWithDefaults() {
  const p = regionTree.value[0]
  const c = p?.children?.[0]
  const d = c?.children?.[0]
  form.receiverName = ''
  form.receiverMobile = ''
  form.provinceId = p?.id ?? ''
  form.cityId = c?.id ?? ''
  form.districtId = d?.id ?? ''
  form.detailAddress = ''
  form.postalCode = ''
  form.addressLabel = ''
  form.isDefault = addresses.value.length === 0
  formError.value = ''
}

function openCreateDialog() {
  editingId.value = null
  resetFormWithDefaults()
  dialogOpen.value = true
}

function openEditDialog(addr: MemberAddressView) {
  editingId.value = addr.id
  form.receiverName = addr.receiverName
  form.receiverMobile = addr.receiverMobile
  form.provinceId = addr.provinceId
  form.cityId = addr.cityId
  form.districtId = addr.districtId
  form.detailAddress = addr.detailAddress
  form.postalCode = addr.postalCode ?? ''
  form.addressLabel = addr.addressLabel ?? ''
  form.isDefault = addr.isDefault
  formError.value = ''
  dialogOpen.value = true
}

async function fetchData() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [addrRes, treeRes] = await Promise.all([
      api.listAddresses(),
      regionTree.value.length > 0
        ? Promise.resolve({ items: regionTree.value, totalNodes: 0 })
        : api.getRegionTree(),
    ])
    addresses.value = addrRes.items
    maxLimit.value = addrRes.maxLimit
    if (treeRes.items.length > 0) {
      regionTree.value = treeRes.items
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载地址簿失败'
  } finally {
    loading.value = false
  }
}

async function handleSave() {
  formError.value = ''
  if (
    !form.receiverName.trim() ||
    !form.receiverMobile.trim() ||
    !form.provinceId ||
    !form.cityId ||
    !form.districtId ||
    !form.detailAddress.trim()
  ) {
    formError.value = '请完整填写收件人、手机号、省市区三级地区和详细地址'
    return
  }

  const payload = {
    receiverName: form.receiverName.trim(),
    receiverMobile: form.receiverMobile.trim(),
    provinceId: form.provinceId,
    cityId: form.cityId,
    districtId: form.districtId,
    detailAddress: form.detailAddress.trim(),
    postalCode: form.postalCode.trim() || null,
    addressLabel: form.addressLabel.trim() || null,
    isDefault: form.isDefault,
  }

  try {
    if (editingId.value) {
      await api.updateAddress(editingId.value, payload)
      toast.success('收货地址已更新')
    } else {
      await api.createAddress(payload)
      toast.success('收货地址已新增')
    }
    dialogOpen.value = false
    await fetchData()
  } catch (error) {
    if (error instanceof ApiError) {
      formError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    formError.value = error instanceof Error ? error.message : '保存收货地址失败'
  }
}

async function handleSetDefault(id: string) {
  try {
    await api.setDefaultAddress(id)
    toast.success('已设为默认收货地址')
    await fetchData()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '设置默认地址失败')
  }
}

async function handleDelete(id: string) {
  try {
    const res = await api.deleteAddress(id)
    addresses.value = res.items
    toast.success('地址已删除')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '删除地址失败')
  }
}

onMounted(() => {
  void fetchData()
})
</script>

<template>
  <div class="space-y-5">
    <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div>
        <h1 class="text-xl font-semibold text-foreground">收货地址簿</h1>
        <p class="mt-0.5 text-xs text-muted-foreground tabular-nums">
          支持标准省/市/区三级行政区划选择，最多保存 {{ maxLimit }} 条有效地址（已存 {{ addresses.length }}/{{ maxLimit }}）。
        </p>
      </div>
      <Button
        type="button"
        :disabled="addresses.length >= maxLimit"
        data-testid="open-create-address-btn"
        @click="openCreateDialog"
      >
        <Plus class="size-4" />
        新增收货地址
      </Button>
    </div>

    <div v-if="loading" class="grid gap-4 sm:grid-cols-2">
      <Skeleton v-for="n in 4" :key="n" class="h-36 w-full rounded-2xl" />
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchData" />

    <EmptyState
      v-else-if="addresses.length === 0"
      title="暂未保存收货地址"
      description="新增常用收货地址后，下单结算时可直接一键选用。"
    >
      <template #action>
        <Button type="button" @click="openCreateDialog">立即新增</Button>
      </template>
    </EmptyState>

    <div v-else class="grid gap-4 sm:grid-cols-2">
      <Card
        v-for="addr in addresses"
        :key="addr.id"
        :data-testid="`address-card-${addr.id}`"
        class="rounded-2xl border border-border shadow-panel"
      >
        <CardHeader class="flex flex-row items-start justify-between gap-2 pb-2">
          <div class="space-y-1">
            <CardTitle class="flex flex-wrap items-center gap-2 text-base">
              <MapPin class="size-4 text-primary" />
              <span>{{ addr.receiverName }}</span>
              <span class="font-mono text-xs font-normal text-muted-foreground">{{ addr.receiverMobile }}</span>
              <Badge v-if="addr.isDefault" variant="success" :data-testid="`address-default-badge-${addr.id}`">
                <CheckCircle2 class="size-3" />
                默认
              </Badge>
              <Badge v-if="addr.addressLabel" variant="outline">{{ addr.addressLabel }}</Badge>
            </CardTitle>
            <CardDescription>{{ addr.provinceName }} {{ addr.cityName }} {{ addr.districtName }}</CardDescription>
          </div>
        </CardHeader>
        <CardContent class="space-y-3 pt-1">
          <p class="text-sm text-foreground">{{ addr.detailAddress }}</p>
          <div class="flex flex-wrap items-center justify-end gap-2 border-t border-border pt-3">
            <Button
              v-if="!addr.isDefault"
              type="button"
              size="sm"
              variant="outline"
              :data-testid="`address-set-default-${addr.id}`"
              @click="handleSetDefault(addr.id)"
            >
              <Star class="size-3.5" />
              设为默认
            </Button>
            <Button
              type="button"
              size="sm"
              variant="ghost"
              :data-testid="`address-edit-${addr.id}`"
              @click="openEditDialog(addr)"
            >
              <Pencil class="size-3.5" />
              编辑
            </Button>
            <Button
              type="button"
              size="sm"
              variant="ghost"
              class="text-danger hover:text-danger"
              :data-testid="`address-delete-${addr.id}`"
              @click="handleDelete(addr.id)"
            >
              <Trash2 class="size-3.5" />
              删除
            </Button>
          </div>
        </CardContent>
      </Card>
    </div>

    <Dialog v-model:open="dialogOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>{{ editingId ? '编辑收货地址' : '新增收货地址' }}</DialogTitle>
          <DialogDescription>省/市/区从国家标准三级区划树选择，确保物流可达与地址快照完整。</DialogDescription>
        </DialogHeader>

        <div class="grid gap-3 sm:grid-cols-2">
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">收件人</label>
            <Input v-model="form.receiverName" placeholder="请输入收件人姓名" data-testid="addr-book-name" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">手机号</label>
            <Input v-model="form.receiverMobile" placeholder="11 位手机号" data-testid="addr-book-mobile" />
          </div>

          <div class="space-y-1 sm:col-span-2">
            <label class="text-xs font-medium text-foreground">所在地区（省 / 市 / 区）</label>
            <div class="grid gap-2 sm:grid-cols-3">
              <Select
                :model-value="form.provinceId"
                :options="provinceOptions"
                placeholder="选择省"
                data-testid="addr-book-province"
                @update:model-value="onProvinceChange"
              />
              <Select
                :model-value="form.cityId"
                :options="cityOptions"
                placeholder="选择市"
                data-testid="addr-book-city"
                @update:model-value="onCityChange"
              />
              <Select
                v-model="form.districtId"
                :options="districtOptions"
                placeholder="选择区/县"
                data-testid="addr-book-district"
              />
            </div>
          </div>

          <div class="space-y-1 sm:col-span-2">
            <label class="text-xs font-medium text-foreground">详细地址</label>
            <Input v-model="form.detailAddress" placeholder="街道、小区、门牌号" data-testid="addr-book-detail" />
          </div>

          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">地址标签（选填）</label>
            <Input v-model="form.addressLabel" placeholder="家 / 公司 / 学校" data-testid="addr-book-label" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">邮编（选填）</label>
            <Input v-model="form.postalCode" placeholder="如 310000" />
          </div>

          <label class="flex items-center gap-2 text-xs text-foreground sm:col-span-2">
            <input v-model="form.isDefault" type="checkbox" class="rounded border-border" data-testid="addr-book-default">
            设为默认收货地址
          </label>

          <p v-if="formError" role="alert" class="text-xs text-danger sm:col-span-2" data-testid="addr-book-error">
            {{ formError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="dialogOpen = false">取消</Button>
          <IdempotentButton :action="handleSave" data-testid="addr-book-submit">保存地址</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
