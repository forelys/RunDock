import cases from '../src/test/resources/event-cases.json' with {type:'json'}
// Test-side fixtures only. Never include private cases in a model prompt.
export const exercises = [
  {
    id:'reschedule',
    initial:()=>true,
    reference:(saved,incoming)=>incoming>saved,
    publicCases:[[[3,2],false]],
    privateCases:cases.RESCHEDULE
  },
  {
    id:'duplicate-request',
    initial:()=>true,
    reference:(seen,id)=>!seen.includes(id),
    publicCases:[[[['a'],'a'],false]],
    privateCases:cases.DUPLICATE_REQUEST
  }
]

export function evaluate(cases, candidate) {
  return cases.every(([args,expected])=>candidate(...structuredClone(args))===expected)
}
