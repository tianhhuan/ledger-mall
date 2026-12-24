<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view v-if="busy" class="note">处理中…</view>
      <view v-if="error" class="error" @tap="reload">{{ error }} · 刷新地址</view>
      <view v-if="editing" class="box">
        <input v-model="form.receiverName" class="field" placeholder="收件人姓名" maxlength="64" />
        <input v-model="form.receiverMobile" class="field" placeholder="手机号" type="number" maxlength="11" />
        <picker v-for="(column, i) in columns" :key="i" :range="column" range-key="name" :value="Math.max(0, indices[i])"
          @change="pick(i, Number($event.detail.value))">
          <view class="field">{{ column[indices[i]]?.name || labels[i] }} ▾</view>
        </picker>
        <input v-model="form.detailAddress" class="field" placeholder="街道、楼栋、门牌号" maxlength="255" />
        <view class="field" @tap="form.isDefault = !form.isDefault">{{ form.isDefault ? '☑' : '☐' }} 设为默认地址</view>
        <view class="row">
          <button size="mini" :disabled="busy" @tap="editing = false">取消</button>
          <button class="primary" size="mini" :disabled="busy" @tap="save">{{ selecting ? '保存并使用' : '保存' }}</button>
        </view>
      </view>
      <template v-else>
        <view v-for="item in addresses" :key="item.id" class="box">
          <view>{{ item.receiverName }} · {{ item.receiverMobile }} {{ item.isDefault ? '默认' : '' }}</view>
          <view class="note">{{ item.provinceName }}{{ item.cityName }}{{ item.districtName }}{{ item.detailAddress }}</view>
          <view class="row">
            <button v-if="selecting" size="mini" :disabled="busy" @tap="choose(item.id)">使用此地址</button>
            <button size="mini" :disabled="busy" @tap="edit(item)">编辑</button>
            <button v-if="!item.isDefault" size="mini" :disabled="busy" @tap="makeDefault(item.id)">设为默认</button>
          </view>
        </view>
        <view v-if="!busy && !error && !addresses.length" class="note">尚未添加地址</view>
        <button class="primary" :disabled="busy || !regions.length" @tap="edit()">新增地址</button>
      </template>
    </template>
  </view>
</template>
<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { computed, ref, shallowRef } from 'vue'
import MemberLogin from '../../components/MemberLogin.vue'
import { miniappApi as api } from '../../api/uniClient'
import { useMemberPage } from '../../utils/memberPage'
import { returnSelection } from './selection'
type Address = Awaited<ReturnType<typeof api.listAddresses>>['items'][number]
const addresses = ref<Address[]>([])
const regions = shallowRef<Awaited<ReturnType<typeof api.regions>>['items']>([])
const editing = ref(false)
const selecting = ref(false)
const labels = ['请选择省', '请选择市', '请选择区县']
const indices = ref([-1, -1, -1])
const columns = computed(() => {
  const cities = regions.value[indices.value[0]]?.children ?? []
  return [regions.value, cities, cities[indices.value[1]]?.children ?? []]
})
function pick(level: number, index: number) {
  indices.value[level] = index
  indices.value.fill(-1, level + 1)
}
const blank = () => ({ receiverName: '', receiverMobile: '', detailAddress: '', isDefault: false })
const form = ref(blank())
let id: string | undefined
onLoad(q => { selecting.value = q?.select === '1' })
function reset() {
  editing.value = false
  addresses.value = []
  form.value = blank()
  id = undefined
  indices.value = [-1, -1, -1]
}
async function load(current: () => boolean) {
  const [book, tree] = await Promise.all([api.listAddresses(), api.regions()])
  if (!current()) return
  addresses.value = book.items
  regions.value = tree.items
  if (!regions.value.length) throw new Error('暂无可选地区')
}
const { signedIn, busy, error, reload, run } = useMemberPage(load, reset)
function edit(address?: Address) {
  id = address?.id
  form.value = address ? {
    receiverName: address.receiverName, receiverMobile: address.receiverMobile,
    detailAddress: address.detailAddress, isDefault: address.isDefault,
  } : blank()
  const ids = [address?.provinceId, address?.cityId, address?.districtId]
  ids.forEach((value, i) => pick(i, columns.value[i].findIndex(r => r.id === value)))
  editing.value = true
}
function choose(addressId: string) { returnSelection({ addressId }) }
function save() {
  const [province, city, district] = columns.value.map((column, i) => column[indices.value[i]])
  const { receiverName, receiverMobile, detailAddress, isDefault } = form.value
  if (!province || !city || !district || !receiverName.trim() || !/^1\d{10}$/.test(receiverMobile) || !detailAddress.trim()) {
    uni.showToast({ title: '请补全地址并检查手机号', icon: 'none' })
    return
  }
  void run(async current => {
    const saved = await api.saveAddress({
      receiverName: receiverName.trim(), receiverMobile: String(receiverMobile), detailAddress: detailAddress.trim(), isDefault,
      provinceId: province.id, cityId: city.id, districtId: district.id,
      postalCode: addresses.value.find(a => a.id === id)?.postalCode,
    }, id)
    if (!current()) return
    editing.value = false
    if (selecting.value) choose(saved.id)
    else await load(current)
  })
}
function makeDefault(addressId: string) {
  void run(async current => {
    await api.setDefault(addressId)
    if (current()) await load(current)
  })
}
</script>
<style scoped src="./member.css"></style>
