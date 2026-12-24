import type { components } from './generated/b2b2c'

type Schemas = components['schemas']
export type MediaPage = Schemas['MallMediaLibraryPage']
export type MediaQuery = { keyword?: string; category?: string; page: number }
export interface MediaLibraryApi {
  listMedia(query: MediaQuery): Promise<MediaPage>
  categorizeMedia(id: string, category: string): Promise<unknown>
  deleteMedia(id: string): Promise<unknown>
  uploadImage(file: File): Promise<Schemas['MallMediaAssetView']>
}

export async function uploadLibraryImage(
  file: File,
  presign: (body: Schemas['MallMediaPresignRequest']) => Promise<Schemas['MallMediaPresignResponse']>,
  confirm: (body: Schemas['MallMediaConfirmRequest']) => Promise<Schemas['MallMediaAssetView']>,
  fetchImpl: typeof fetch,
  buildUrl: (path: string) => string,
) {
  if (!/^image\/(jpeg|png|gif|webp)$/.test(file.type) || !file.size || file.size > 5242880) {
    throw new Error('请选择不超过 5 MB 的 JPEG、PNG、GIF 或 WebP 图片')
  }
  const ticket = await presign({ fileName: file.name, contentType: file.type, sizeBytes: file.size, bizFolder: 'library' })
  // A presigned PUT must not receive the portal's bearer token or cookies.
  const target = ticket.uploadUrl.startsWith('/') ? buildUrl(ticket.uploadUrl) : ticket.uploadUrl
  const result = await fetchImpl(target, {
    method: ticket.method, credentials: 'omit', headers: { 'Content-Type': file.type, ...ticket.headers },
    body: await file.arrayBuffer(),
  })
  if (!result.ok) throw new Error(`上传失败（${result.status}），请重新选择图片`)
  return confirm({ objectKey: ticket.objectKey, fileName: file.name })
}
