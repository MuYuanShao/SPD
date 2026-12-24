import { test, expect } from '@playwright/test'

test.skip(!process.env.SPD_E2E_PACK_TEMPLATE, '专用于隔离库验收')

test('P2 业务入口按权限加载真实数据', async ({page})=>{
  test.setTimeout(90000)
  await page.goto('/features/receiving-acceptance')
  await page.getByRole('textbox',{name:'用户名'}).fill(process.env.SPD_E2E_USERNAME!)
  await page.getByRole('textbox',{name:'密码'}).fill(process.env.SPD_E2E_PASSWORD!)
  await page.getByRole('button',{name:/^登\s*录$/}).click()
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  async function verify(path:string,action:()=>Promise<unknown>){
    const wait=page.waitForResponse(r=>new URL(r.url()).pathname==='/api'+path && r.request().method()==='GET')
    await action()
    const result=await wait
    expect(result.status()).toBe(200)
    expect((await result.json()).code).toBe(0)
  }
  await button('新增收货').click()
  await verify('/receiving-orders/ocr',()=>button('配送单识别').click())
  await expect(page.getByText('配送单识别与核对',{exact:true})).toBeVisible()
  await page.goto('/features/cold-chain-monitoring')
  await verify('/operational-closure/cold-chain/reagents',()=>button('试剂管理').click())
  await verify('/surgery',()=>page.goto('/features/high-value-consumables?tab=surgery'))
  await expect(page.locator('.surgery')).toBeVisible()
  await verify('/supplier-performance',()=>page.goto('/features/supplier-performance'))
  await page.goto('/features/supplier-delivery-ledger-report')
  await verify('/report-center/supplier-delivery-ledger/subscriptions',()=>button('我的订阅').click())
})
