// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle

import io.cratis.chronicle.branches.BranchName

/**
 * Thrown when work running in a branch starts another branch; Chronicle has no branch on a branch.
 *
 * @param name The name of the branch that was to be started.
 * @param namespace The namespace of the branch the work runs in.
 */
public class BranchCannotStartInABranch(name: BranchName, namespace: String) :
    IllegalStateException("The branch '$name' cannot be started from '$namespace': work running in a branch cannot start another branch.")
