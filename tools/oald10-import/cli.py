"""All commands are offline and read/write files only; never import into MySQL."""
import argparse
import sys
from core import canonical, load, save, check, output_outside_inputs

def main():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest='command',required=True)
    for name in ['inventory','build','validate','inspect','verify-morphology','evaluate']:
        s=sub.add_parser(name)
        if name in {'inventory','build'}: s.add_argument('--source',required=True)
        if name=='build':
            s.add_argument('--output',required=True); s.add_argument('--dataset-version',required=True)
            s.add_argument('--expected-source-hash',required=True)
        if name in {'validate','inspect','verify-morphology','evaluate'}: s.add_argument('--bundle',required=True)
        if name=='evaluate':
            s.add_argument('--source',required=True)
            s.add_argument('--frequency',required=True)
            s.add_argument('--samples',required=True)
            s.add_argument('--private-output',required=True)
        s.add_argument('--report')
    args=p.parse_args()
    inputs=[getattr(args,name,None) for name in ['source','bundle','frequency','samples']]
    for output in [args.report,getattr(args,'output',None),getattr(args,'private_output',None)]:
        if output is not None:output_outside_inputs(output,inputs)
    if args.command=='inventory':
        from source import inventory
        result=inventory(args.source)
    elif args.command=='build':
        from bundle import build
        result=build(args.source,args.output,args.dataset_version,args.expected_source_hash)
    elif args.command in {'validate','inspect'}:
        from validate import validate
        result=validate(args.bundle)
        if args.command=='inspect':
            from pathlib import Path
            result['manifest']=load(Path(args.bundle)/'manifest.json')
    elif args.command=='verify-morphology':
        from evaluation import verify_morphology
        result=verify_morphology(args.bundle)
    else:
        from evaluation import evaluate
        result=evaluate(args.bundle,args.frequency,args.samples,args.private_output,args.source)
    if args.report: save(args.report,result)
    print(canonical(result))

if __name__=='__main__':
    try:
        main()
    except (ValueError,OSError) as error:
        print(str(error),file=sys.stderr)
        sys.exit(2)
