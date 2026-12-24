import java.util.*;
import java.math.BigDecimal;
import java.lang.reflect.*;
class LotProbe {
  static Map<String,Object> row(long id, String lot, long supplier) {
    return Map.of("supplierId",supplier,"ownershipType","consignment","settlementMode","consume",
      "batchId",id,"productionBatchNo",lot,"lotNo",lot,"reservedQty",BigDecimal.valueOf(5));
  }
  public static void main(String[] args) throws Exception {
    Method p=Class.forName("com.hospital.spd.supplychain.service.ReceivingOrderService")
      .getDeclaredMethod("settlementPoint",Map.class);
    p.setAccessible(true);
    for(int[] v:new int[][]{{0,0},{0,1},{1,0}})
      System.out.println(Arrays.toString(v)+" "+p.invoke(null,Map.of("highValue",v[0],"quotaManaged",v[1])));
    Method m=Class.forName("com.hospital.spd.supplychain.service.PackingTaskService")
      .getDeclaredMethod("requireCompatiblePackageSources",List.class,BigDecimal.class);
    m.setAccessible(true);
    for(var b:List.of(row(201,"A",1),row(201,"B",1),row(201,"A",2))) {
      String key=b.get("productionBatchNo")+"/"+b.get("supplierId");
      try {m.invoke(null,List.of(row(200,"A",1),b),BigDecimal.TEN);System.out.println(key+" accepted");}
      catch(InvocationTargetException e){System.out.println(key+" "+e.getCause().getClass());}
    }
  }
}
