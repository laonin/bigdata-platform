package com.bdp.feature.ai.service;

import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import java.util.List;
import java.util.Map;

/** Invoke the existing parser class with synthetic metadata only. */
public final class Rule64 {
    static void expect(StructuredFeatureIntent intent,int days) {
        if (intent==null || intent.getWindowValue()!=days || !"DAY".equals(intent.getWindowUnit())
            || !"ROLLING".equals(intent.getWindowType()) || !"WITHDRAW".equals(intent.getFilterBizType())
            || !List.of("user_id").equals(intent.getDimensions()) || !"MAX".equals(intent.getMetricType())
            || !"amount".equals(intent.getAmountField()) || !intent.isUseFxConversion()
            || !"USD".equals(intent.getTargetCurrency()) || !"rates".equals(intent.getFxLookupCode())
            || !"ledger".equals(intent.getSourceDatasourceCode()) || !"events".equals(intent.getSourceTable()))
            throw new AssertionError("F1 unexpected intent for "+days+" days");
    }
    public static void main(String[] args) {
        var ctx=new CrossSourceMetadataContext();
        var src=new CrossSourceMetadataContext.KafkaSourceSchema();
        src.setDatasourceId(1L);
        src.setDatasourceCode("ledger");
        src.setCandidateDimensions(List.of("user_id"));
        src.setTableSchemas(Map.of("tableName","events","fields",Map.of("user_id","STRING","currency","STRING",
            "event_time","BIGINT","amount","DECIMAL","biz_type","STRING")));
        ctx.setKafkaSources(List.of(src));
        var fx=new CrossSourceMetadataContext.HBaseLookupSchema();
        fx.setDatasourceId(3L);
        fx.setDatasourceCode("rates");
        fx.setTableName("rates");
        fx.setRowKeyRule("currency");
        fx.setQualifiers(List.of("usd_rate"));
        ctx.setHbaseLookups(List.of(fx));
        for(boolean rulesOnly : List.of(true,false)) {
            var prior=UsdWithdrawalRule.parse("最近 3 天按用戶統計出金最大折 U 金額","zh-TW",ctx,1L,null,rulesOnly).getIntent();
            expect(prior,3);
            for (String edit:List.of("修改為近30日","修改为近30日","改成近30日","修改為近 30 日")) {
                expect(UsdWithdrawalRule.parse(edit,"zh-TW",ctx,1L,prior,rulesOnly).getIntent(),30);
                expect(prior,3);
            }
            int rejected=0;
            for (String token:List.of("3 0","3\n0","３　０","3\t0","三 0","3\u00a00","3\u202f0")) {
                for(boolean edit:List.of(false,true)) {
                    String msg=edit?"修改為近"+token+"日":"最近"+token+"天按用戶統計出金最大折 U 金額";
                    var out=UsdWithdrawalRule.parse(msg,"zh-TW",ctx,1L,edit?prior:null,rulesOnly);
                    if(out==null || !"CLARIFY".equals(out.getAction()) || out.getIntent()!=null
                        || !UsdWithdrawalRule.compact(msg).isEmpty())
                        throw new AssertionError("F3 accepted or delegated "+msg);
                    rejected++;
                }
            }
            System.out.printf("F1/F3 rulesOnly=%b initial=3 edits=4x30 days splitNumbers=%d CLARIFY%n",rulesOnly,rejected);
        }
    }
}
