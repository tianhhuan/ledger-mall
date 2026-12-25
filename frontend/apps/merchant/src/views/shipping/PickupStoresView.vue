<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { MapPin, Plus, RefreshCw, Users } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  Input,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  toast,
} from '@ledgermall/ui'
import type {
  PickupBusinessHoursView,
  PickupSettingView,
  PickupStaffView,
  PickupStoreCreateRequest,
  PickupStoreStatus,
  PickupStoreView,
} from '@/api/merchantClient'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'

const auth = useMerchantAuthStore()
const api = getMerchantApi()
const canWrite = computed(() => auth.isAuthenticated)
const loading = ref(true)
const saving = ref(false)
const errorMessage = ref('')
const setting = shallowRef<PickupSettingView | null>(null)
const stores = shallowRef<PickupStoreView[]>([])
const selected = shallowRef<PickupStoreView | null>(null)

function defaultHours(): PickupBusinessHoursView[] {
  return Array.from({ length: 7 }, (_, i) => ({
    dayOfWeek: i + 1,
    openTime: '09:00',
    closeTime: '18:00',
    closed: i === 6,
  }))
}
function cloneHours(hours: PickupBusinessHoursView[]): PickupBusinessHoursView[] {
  const byDay = new Map(hours.map((h) => [h.dayOfWeek, h]))
  return Array.from({ length: 7 }, (_, i) => {
    const existing = byDay.get(i + 1)
    return existing
      ? { ...existing }
      : { dayOfWeek: i + 1, openTime: '09:00', closeTime: '18:00', closed: false }
  })
}

const createForm = reactive({
  storeNo: '',
  name: '',
  contactName: '',
  contactMobile: '',
  provinceName: '浙江省',
  cityName: '杭州市',
  districtName: '西湖区',
  detailAddress: '',
  regionCode: 'DEFAULT',
  status: 'ACTIVE' as PickupStoreStatus,
  hours: defaultHours(),
})
const editForm = reactive({
  name: '',
  contactName: '',
  contactMobile: '',
  provinceName: '',
  cityName: '',
  districtName: '',
  detailAddress: '',
  regionCode: 'DEFAULT',
  status: 'ACTIVE' as PickupStoreStatus,
  hours: defaultHours(),
  spuIdsText: '',
})
const staffForm = reactive({
  staffNo: '',
  name: '',
  mobile: '',
  roleCode: 'VERIFIER' as 'VERIFIER' | 'MANAGER',
  operatorId: '',
})

const statusOptions: PickupStoreStatus[] = ['ACTIVE', 'DISABLED']

function selectStore(store: PickupStoreView) {
  selected.value = store
  editForm.name = store.name
  editForm.contactName = store.contactName
  editForm.contactMobile = store.contactMobile
  editForm.provinceName = store.provinceName
  editForm.cityName = store.cityName
  editForm.districtName = store.districtName
  editForm.detailAddress = store.detailAddress
  editForm.regionCode = store.regionCode
  editForm.status = store.status
  editForm.hours = cloneHours(store.businessHours)
  editForm.spuIdsText = store.productSpuIds.join(',')
}

async function load() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [settingRes, storesRes] = await Promise.all([
      api.getPickupSetting(),
      api.listPickupStores({ page: 1, pageSize: 50 }),
    ])
    setting.value = settingRes
    stores.value = storesRes.items
    if (selected.value) {
      const refreshed = storesRes.items.find((s) => s.id === selected.value?.id)
      if (refreshed) selectStore(refreshed)
    } else if (storesRes.items.length > 0) {
      selectStore(storesRes.items[0])
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载门店自提配置失败'
  } finally {
    loading.value = false
  }
}

async function createStore() {
  if (!canWrite.value || saving.value) return
  if (!createForm.storeNo.trim() || !createForm.name.trim() || !createForm.detailAddress.trim()) {
    toast.error('请填写门店编号、名称与详细地址')
    return
  }
  saving.value = true
  try {
    const body: PickupStoreCreateRequest = {
      storeNo: createForm.storeNo.trim(),
      name: createForm.name.trim(),
      contactName: createForm.contactName.trim(),
      contactMobile: createForm.contactMobile.trim(),
      provinceName: createForm.provinceName.trim(),
      cityName: createForm.cityName.trim(),
      districtName: createForm.districtName.trim(),
      detailAddress: createForm.detailAddress.trim(),
      regionCode: createForm.regionCode.trim() || null,
      businessHours: createForm.hours,
      status: createForm.status,
    }
    const created = await api.createPickupStore(body)
    toast.success(`门店 ${created.name} 创建成功`)
    createForm.storeNo = ''
    createForm.name = ''
    createForm.detailAddress = ''
    await load()
    selectStore(created)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '创建门店失败')
  } finally {
    saving.value = false
  }
}

async function saveStore() {
  if (!canWrite.value || !selected.value || saving.value) return
  saving.value = true
  try {
    const updated = await api.updatePickupStore(selected.value.id, {
      version: selected.value.version,
      name: editForm.name.trim(),
      contactName: editForm.contactName.trim(),
      contactMobile: editForm.contactMobile.trim(),
      provinceName: editForm.provinceName.trim(),
      cityName: editForm.cityName.trim(),
      districtName: editForm.districtName.trim(),
      detailAddress: editForm.detailAddress.trim(),
      regionCode: editForm.regionCode.trim() || null,
      businessHours: editForm.hours,
      status: editForm.status,
    })
    selected.value = updated
    stores.value = stores.value.map((s) => (s.id === updated.id ? updated : s))
    selectStore(updated)
    toast.success('门店信息已更新')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新门店失败')
  } finally {
    saving.value = false
  }
}

async function saveProducts() {
  if (!canWrite.value || !selected.value || saving.value) return
  const ids = editForm.spuIdsText.split(',').map((s) => s.trim()).filter(Boolean)
  saving.value = true
  try {
    const updated = await api.replacePickupStoreProducts(selected.value.id, { spuIds: ids })
    selected.value = updated
    stores.value = stores.value.map((s) => (s.id === updated.id ? updated : s))
    selectStore(updated)
    toast.success('门店可提商品已更新')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新可提商品失败')
  } finally {
    saving.value = false
  }
}

async function addStaff() {
  if (!canWrite.value || !selected.value || saving.value) return
  if (!staffForm.staffNo.trim() || !staffForm.name.trim() || !staffForm.mobile.trim()) {
    toast.error('请填写核销人员编号、姓名与手机号')
    return
  }
  saving.value = true
  try {
    await api.createPickupStaff(selected.value.id, {
      staffNo: staffForm.staffNo.trim(),
      name: staffForm.name.trim(),
      mobile: staffForm.mobile.trim(),
      roleCode: staffForm.roleCode,
      ...(staffForm.operatorId.trim() ? { operatorId: staffForm.operatorId.trim() } : {}),
      status: 'ACTIVE',
    })
    staffForm.staffNo = ''
    staffForm.name = ''
    staffForm.mobile = ''
    toast.success('核销人员已创建')
    await load()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '创建核销人员失败')
  } finally {
    saving.value = false
  }
}

async function toggleStaff(staff: PickupStaffView) {
  if (!canWrite.value || saving.value) return
  saving.value = true
  try {
    await api.updatePickupStaff(staff.id, {
      version: staff.version,
      name: staff.name,
      mobile: staff.mobile,
      roleCode: staff.roleCode,
      status: staff.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE',
      operatorId: staff.operatorId ?? null,
    })
    toast.success(staff.status === 'ACTIVE' ? '核销人员已停用' : '核销人员已启用')
    await load()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新核销人员失败')
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="space-y-5" data-testid="merchant-pickup-view">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">本店自提门店管理</h1>
        <p class="mt-1 text-xs text-muted-foreground">
          维护本店门店、营业时间、可提商品与核销人员；平台自提开关默认关闭。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" :disabled="loading" data-testid="merchant-pickup-refresh" @click="load">
        <RefreshCw :class="{ 'animate-spin': loading }" /> 刷新
      </Button>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="load" />
    <Skeleton v-else-if="loading" class="h-32 rounded-xl" />

    <template v-else>
      <Card data-testid="merchant-pickup-setting-card">
        <CardHeader class="pb-2">
          <CardTitle class="text-base">平台自提开关状态</CardTitle>
          <CardDescription class="text-xs">
            当前状态：<StatusBadge :status="setting?.enabled ? 'ACTIVE' : 'DISABLED'" :label="setting?.enabled ? '自提已开启' : '自提已关闭（暂未开放）'" />
            （由平台管理员统一开关；默认关闭直到核销能力完成）
          </CardDescription>
        </CardHeader>
      </Card>

      <div class="grid gap-4 lg:grid-cols-5">
        <Card class="lg:col-span-2" data-testid="merchant-pickup-stores-card">
          <CardHeader class="pb-2">
            <CardTitle class="flex items-center gap-2 text-base"><MapPin class="size-4" /> 门店列表</CardTitle>
            <CardDescription class="text-xs">共 {{ stores.length }} 家门店；仅显示当前商户门店。</CardDescription>
          </CardHeader>
          <CardContent class="space-y-2">
            <EmptyState v-if="stores.length === 0" title="暂无门店" description="在右侧创建本店第一家自提门店。" />
            <button
              v-for="store in stores"
              :key="store.id"
              type="button"
              :data-testid="`merchant-pickup-store-${store.id}`"
              class="w-full rounded-xl border p-3 text-left text-xs transition-colors"
              :class="selected?.id === store.id ? 'border-primary bg-primary/5' : 'border-border hover:border-primary/40'"
              @click="selectStore(store)"
            >
              <div class="flex items-center justify-between gap-2">
                <span class="font-semibold">{{ store.name }}（{{ store.storeNo }}）</span>
                <StatusBadge :status="store.status" />
              </div>
              <div class="mt-1 text-muted-foreground">商户 #{{ store.merchantId }} · {{ store.contactName }} {{ store.contactMobile }}</div>
              <div class="mt-0.5 text-muted-foreground">{{ store.cityName }} {{ store.detailAddress }} · 可提商品 {{ store.productSpuIds.length }} · 核销员 {{ store.staff.length }}</div>
            </button>
          </CardContent>
        </Card>

        <div class="space-y-4 lg:col-span-3">
          <Card data-testid="merchant-pickup-create-card">
            <CardHeader class="pb-2">
              <CardTitle class="flex items-center gap-2 text-base"><Plus class="size-4" /> 新建门店</CardTitle>
              <CardDescription class="text-xs">仅可创建和维护当前商户自提门店。</CardDescription>
            </CardHeader>
            <CardContent class="space-y-3">
              <div class="grid gap-2 sm:grid-cols-3">
                <Input v-model="createForm.storeNo" placeholder="门店编号" data-testid="merchant-pickup-create-store-no" />
                <Input v-model="createForm.name" placeholder="门店名称" data-testid="merchant-pickup-create-name" />
                <Input v-model="createForm.contactName" placeholder="联系人" data-testid="merchant-pickup-create-contact" />
                <Input v-model="createForm.contactMobile" placeholder="联系电话" data-testid="merchant-pickup-create-mobile" />
                <Input v-model="createForm.regionCode" placeholder="区域码" data-testid="merchant-pickup-create-region" />
                <Input v-model="createForm.provinceName" placeholder="省" data-testid="merchant-pickup-create-province" />
                <Input v-model="createForm.cityName" placeholder="市" data-testid="merchant-pickup-create-city" />
                <Input v-model="createForm.districtName" placeholder="区/县" data-testid="merchant-pickup-create-district" />
              </div>
              <Input v-model="createForm.detailAddress" placeholder="详细地址" data-testid="merchant-pickup-create-address" />
              <div class="grid grid-cols-2 gap-1.5 sm:grid-cols-4">
                <div v-for="h in createForm.hours" :key="`c-${h.dayOfWeek}`" class="rounded-lg border border-border p-2 text-[11px]">
                  <div class="font-medium">周{{ h.dayOfWeek }}</div>
                  <div class="mt-1 flex items-center gap-1">
                    <input v-model="h.openTime" class="w-14 rounded border border-input px-1 py-0.5" />
                    <span>-</span>
                    <input v-model="h.closeTime" class="w-14 rounded border border-input px-1 py-0.5" />
                  </div>
                  <label class="mt-1 flex items-center gap-1 text-muted-foreground"><input v-model="h.closed" type="checkbox" /> 休息</label>
                </div>
              </div>
              <Button type="button" size="sm" :disabled="!canWrite || saving" data-testid="merchant-pickup-create-submit" @click="createStore">创建门店</Button>
            </CardContent>
          </Card>

          <Card v-if="selected" data-testid="merchant-pickup-edit-card">
            <CardHeader class="pb-2">
              <CardTitle class="text-base">编辑门店 · {{ selected.name }}（版本 {{ selected.version }}）</CardTitle>
              <CardDescription class="text-xs">营业时间按周 1-7 配置；可提商品按 SPU ID 逗号分隔维护。</CardDescription>
            </CardHeader>
            <CardContent class="space-y-3">
              <div class="grid gap-2 sm:grid-cols-3">
                <Input v-model="editForm.name" placeholder="门店名称" data-testid="merchant-pickup-edit-name" />
                <Input v-model="editForm.contactName" placeholder="联系人" data-testid="merchant-pickup-edit-contact" />
                <Input v-model="editForm.contactMobile" placeholder="联系电话" data-testid="merchant-pickup-edit-mobile" />
                <Input v-model="editForm.provinceName" placeholder="省" data-testid="merchant-pickup-edit-province" />
                <Input v-model="editForm.cityName" placeholder="市" data-testid="merchant-pickup-edit-city" />
                <Input v-model="editForm.districtName" placeholder="区/县" data-testid="merchant-pickup-edit-district" />
                <Input v-model="editForm.detailAddress" placeholder="详细地址" data-testid="merchant-pickup-edit-address" />
                <Input v-model="editForm.regionCode" placeholder="区域码" data-testid="merchant-pickup-edit-region" />
                <select v-model="editForm.status" class="h-10 rounded-md border border-input bg-card px-2 text-sm" data-testid="merchant-pickup-edit-status">
                  <option v-for="s in statusOptions" :key="s" :value="s">{{ s }}</option>
                </select>
              </div>
              <div class="grid grid-cols-2 gap-1.5 sm:grid-cols-4">
                <div v-for="h in editForm.hours" :key="`e-${h.dayOfWeek}`" class="rounded-lg border border-border p-2 text-[11px]">
                  <div class="font-medium">周{{ h.dayOfWeek }}</div>
                  <div class="mt-1 flex items-center gap-1">
                    <input v-model="h.openTime" class="w-14 rounded border border-input px-1 py-0.5" />
                    <span>-</span>
                    <input v-model="h.closeTime" class="w-14 rounded border border-input px-1 py-0.5" />
                  </div>
                  <label class="mt-1 flex items-center gap-1 text-muted-foreground"><input v-model="h.closed" type="checkbox" /> 休息</label>
                </div>
              </div>
              <Button type="button" size="sm" :disabled="!canWrite || saving" data-testid="merchant-pickup-edit-submit" @click="saveStore">保存门店信息</Button>
              <div class="flex flex-wrap items-end gap-2 border-t border-border pt-3">
                <div class="min-w-64 flex-1">
                  <label class="text-xs text-muted-foreground">可提商品 SPU ID（逗号分隔）</label>
                  <Input v-model="editForm.spuIdsText" placeholder="例如 101,102" data-testid="merchant-pickup-products-input" />
                </div>
                <Button type="button" size="sm" variant="outline" :disabled="!canWrite || saving" data-testid="merchant-pickup-products-save" @click="saveProducts">保存可提商品</Button>
              </div>
            </CardContent>
          </Card>

          <Card v-if="selected" data-testid="merchant-pickup-staff-card">
            <CardHeader class="pb-2">
              <CardTitle class="flex items-center gap-2 text-base"><Users class="size-4" /> 核销人员</CardTitle>
              <CardDescription class="text-xs">维护门店核销人员目录，停用后保留审计记录。</CardDescription>
            </CardHeader>
            <CardContent class="space-y-3">
              <Table>
                <TableHeader>
                  <TableRow><TableHead>编号</TableHead><TableHead>姓名</TableHead><TableHead>手机号</TableHead><TableHead>角色</TableHead><TableHead>状态</TableHead><TableHead /></TableRow>
                </TableHeader>
                <TableBody>
                  <TableRow v-for="staff in selected.staff" :key="staff.id" :data-testid="`merchant-pickup-staff-${staff.id}`">
                    <TableCell class="font-mono text-xs">{{ staff.staffNo }}</TableCell>
                    <TableCell class="text-xs">{{ staff.name }}</TableCell>
                    <TableCell class="text-xs">{{ staff.mobile }}</TableCell>
                    <TableCell><Badge variant="outline">{{ staff.roleCode }}</Badge></TableCell>
                    <TableCell><StatusBadge :status="staff.status" /></TableCell>
                    <TableCell class="text-right">
                      <Button type="button" size="sm" variant="outline" :disabled="!canWrite || saving" :data-testid="`merchant-pickup-staff-toggle-${staff.id}`" @click="toggleStaff(staff)">
                        {{ staff.status === 'ACTIVE' ? '停用' : '启用' }}
                      </Button>
                    </TableCell>
                  </TableRow>
                </TableBody>
              </Table>
              <div class="grid gap-2 sm:grid-cols-5">
                <Input v-model="staffForm.staffNo" placeholder="人员编号" data-testid="merchant-pickup-staff-no" />
                <Input v-model="staffForm.name" placeholder="姓名" data-testid="merchant-pickup-staff-name" />
                <Input v-model="staffForm.mobile" placeholder="手机号" data-testid="merchant-pickup-staff-mobile" />
                <select v-model="staffForm.roleCode" class="h-10 rounded-md border border-input bg-card px-2 text-sm" data-testid="merchant-pickup-staff-role">
                  <option value="VERIFIER">VERIFIER</option>
                  <option value="MANAGER">MANAGER</option>
                </select>
                <Button type="button" size="sm" :disabled="!canWrite || saving" data-testid="merchant-pickup-staff-add" @click="addStaff">新增核销员</Button>
              </div>
            </CardContent>
          </Card>
        </div>
      </div>
    </template>
  </div>
</template>
