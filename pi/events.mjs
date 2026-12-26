// Test-side fixtures only. Never include private cases in a model prompt.
export const exercises = [
  {
    id:'reschedule',
    initial:()=>true,
    reference:(saved,incoming)=>incoming>saved,
    publicCases:[[[3,2],false]],
    privateCases:[[[2,2],false],[[1,5],true],[[21,10],false],[[0,1],true]]
  },
  {
    id:'duplicate-request',
    initial:()=>true,
    reference:(seen,id)=>!seen.includes(id),
    publicCases:[[[['a'],'a'],false]],
    privateCases:[[[[],'b'],true],[[['a','b'],'b'],false],[[['a'],'A'],true],[[['ab'],'a'],true]]
  }
]

export function evaluate(cases, candidate) {
  return cases.every(([args,expected])=>candidate(...structuredClone(args))===expected)
}
