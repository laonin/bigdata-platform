// Convert each instant separately. Offsets can change between business time and dispatch.
export function wallClock(zone?:string) {
  try {
    if(!zone?.trim())return;
    const format=new Intl.DateTimeFormat('en-GB',{
      timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit',hourCycle:'h23',
      hour:'2-digit',minute:'2-digit',second:'2-digit',timeZoneName:'longOffset'
    });
    return (date:Date)=>{
      const p=Object.fromEntries(format.formatToParts(date).map(({type,value})=>[type,value]));
      return p.year+'-'+p.month+'-'+p.day+' '+p.hour+':'+p.minute+':'+p.second+' '+p.timeZoneName.replace('GMT','UTC');
    };
  }catch{return;}
}

export function instant(value?:number|null) {
  if(value==null||!Number.isSafeInteger(value))return;
  const date=new Date(value);
  return Number.isFinite(date.getTime())?date:undefined;
}
