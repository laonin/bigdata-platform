import type { DatasourceAsset as Asset } from '../../../types/api';
import {formatCode,inspect,pin,selectedTypes,type Design,type Scope} from './design';
import {list,type Named} from './library';

// This scoped snapshot carries only the choices needed for review. Mappings belong to
// the feature rule, not the job launch API. Never retain a connection object here.
export interface Deployment extends Scope {
  id?:string;
  revision?:number;
  original?:{name:string;changed:number};
  name:string;
  dirty:boolean;
  draft:Required<Design>;
  format:string;
  schema:string;
}
export type ReviewIssue='staleInput'|'staleOutput'|'revisionChanged'|'checkFailed';
export type Review=(plan:Deployment)=>Promise<ReviewIssue|undefined>;

function schema(source:Asset,dimensions:string[]){
  const fields=source.schemaMetadata.fields as Record<string,unknown>;
  return JSON.stringify([source.discriminatorField??'',...dimensions.map(field=>fields[field])]);
}

export function snapshot(scope:Scope,base:Named|undefined,name:string,dirty:boolean,
                         input:Asset,output:Asset,dimensions:string[]):Deployment {
  return {
    actor:scope.actor,environment:scope.environment,id:base?.id,revision:base?.revision,name,dirty,
    original:base && {name:base.name,changed:base.changed},
    draft:{input:pin(input),output:pin(output),dimensions:[...dimensions],types:selectedTypes(input,dimensions)},
    format:formatCode(input.eventFormat)!,schema:schema(input,dimensions)
  };
}

export function assetIssue(plan:Deployment,assets:Asset[]):ReviewIssue|undefined {
  const {input,output,issue}=inspect(plan.draft,assets,plan.environment);
  if(!input)return 'staleInput';
  if(!output)return 'staleOutput';
  if(issue || formatCode(input.eventFormat)!==plan.format ||
      schema(input,plan.draft.dimensions)!==plan.schema)return 'staleInput';
}

export async function revisionIssue(plan:Deployment):Promise<ReviewIssue|undefined> {
  if(!plan.id)return;
  const current=(await list(plan)).rows.find(row=>row.id===plan.id);
  if(!current || current.revision!==plan.revision)return 'revisionChanged';
}
